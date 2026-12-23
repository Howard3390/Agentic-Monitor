package com.agentic.monitor.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 加载项目根目录的 .env（兼容旧项目配置方式），优先级：
 * 命令行参数 / Java 系统属性 / 操作系统环境变量 &gt; .env &gt; application*.yml 默认值。
 * 因此真实环境变量始终可以覆盖 .env 中的同名配置，.env 也可以覆盖 yml 中的默认值。
 */
public class DotEnvEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    private static final String PROPERTY_SOURCE_NAME = "dotenvFile";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String configured = environment.getProperty("APP_ENV_FILE", ".env");
        Path path = Path.of(configured);
        if (!Files.isRegularFile(path)) {
            return;
        }
        Map<String, Object> values = parse(path);
        if (values.isEmpty()) {
            return;
        }
        MutablePropertySources sources = environment.getPropertySources();
        MapPropertySource source = new MapPropertySource(PROPERTY_SOURCE_NAME, values);
        if (sources.contains("systemEnvironment")) {
            // 放在操作系统环境变量之后、配置文件之前：环境变量优先
            sources.addAfter("systemEnvironment", source);
        } else {
            sources.addLast(source);
        }
    }

    static Map<String, Object> parse(Path path) {
        Map<String, Object> values = new LinkedHashMap<>();
        List<String> lines;
        try {
            lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return values;
        }
        for (String rawLine : lines) {
            String line = rawLine.strip();
            if (line.startsWith("\uFEFF")) {
                line = line.substring(1).strip();
            }
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("export ")) {
                line = line.substring("export ".length()).strip();
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).strip();
            String value = line.substring(eq + 1).strip();
            if (value.length() >= 2 && ((value.startsWith("\"") && value.endsWith("\""))
                    || (value.startsWith("'") && value.endsWith("'")))) {
                value = value.substring(1, value.length() - 1);
            }
            if (!key.isEmpty()) {
                values.put(key, value);
            }
        }
        return values;
    }

    @Override
    public int getOrder() {
        // 在 ConfigData（application*.yml）加载之后执行
        return Ordered.LOWEST_PRECEDENCE;
    }

    @SuppressWarnings("unused")
    private static boolean contains(MutablePropertySources sources, String name) {
        PropertySource<?> source = sources.get(name);
        return source != null;
    }
}