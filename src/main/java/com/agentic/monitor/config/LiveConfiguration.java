package com.agentic.monitor.config;

import com.agentic.monitor.model.ModelClient;
import com.agentic.monitor.model.OpenAiModelClient;
import com.agentic.monitor.probe.DockerProbe;
import com.agentic.monitor.probe.EnvProvider;
import com.agentic.monitor.probe.JdbcMySqlProbe;
import com.agentic.monitor.probe.MySqlProbe;
import com.agentic.monitor.probe.Snmp4jProbe;
import com.agentic.monitor.probe.SnmpProbe;
import com.agentic.monitor.probe.SshDockerProbe;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;

/**
 * live 模式：真实模型（AgentScope OpenAIChatModel，OpenAI Chat Completions 兼容接口）+ 三种真实只读探针 + 独立应用库（MySQL）。
 * 缺少必要配置时启动即失败并明确列出缺失项，绝不静默回退到模拟数据。
 */
@Configuration
@Profile("live")
public class LiveConfiguration {

    static final List<String> REQUIRED_KEYS = List.of(
            "MODEL_API_KEY", "MODEL_BASE_URL", "MODEL_NAME",
            "APP_DB_URL", "APP_DB_USER", "APP_DB_PASSWORD");

    private final Environment environment;

    public LiveConfiguration(Environment environment) {
        this.environment = environment;
        validate(environment);
    }

    static void validate(Environment environment) {
        List<String> missing = new ArrayList<>();
        for (String key : REQUIRED_KEYS) {
            String value = environment.getProperty(key);
            if (value == null || value.isBlank()) {
                missing.add(key);
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("live 模式缺少必要配置：" + String.join(", ", missing)
                    + "。请在项目根目录 .env 或环境变量中配置（参考 .env.example），不会回退到模拟数据。");
        }
        String baseUrl = environment.getProperty("MODEL_BASE_URL").trim();
        if (!baseUrl.startsWith("https://")) {
            throw new IllegalStateException("MODEL_BASE_URL 必须使用 HTTPS（https:// 开头）");
        }
    }

    @Bean
    public DataSource dataSource() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(environment.getProperty("APP_DB_URL").trim());
        config.setUsername(environment.getProperty("APP_DB_USER").trim());
        config.setPassword(environment.getProperty("APP_DB_PASSWORD"));
        config.setMaximumPoolSize(5);
        config.setConnectionTimeout(6000);
        config.setPoolName("agentic-monitor-app-db");
        return new HikariDataSource(config);
    }

    @Bean
    public ModelClient modelClient() {
        String apiKey = environment.getProperty("MODEL_API_KEY").trim();
        String rawBaseUrl = environment.getProperty("MODEL_BASE_URL");
        String modelName = environment.getProperty("MODEL_NAME").trim();
        return OpenAiModelClient.create(apiKey, rawBaseUrl, modelName);
    }

    @Bean
    public SnmpProbe snmpProbe(EnvProvider envProvider) {
        return new Snmp4jProbe(envProvider);
    }

    @Bean
    public DockerProbe dockerProbe(EnvProvider envProvider, ObjectMapper objectMapper) {
        return new SshDockerProbe(envProvider, objectMapper);
    }

    @Bean
    public MySqlProbe mySqlProbe(EnvProvider envProvider) {
        return new JdbcMySqlProbe(envProvider);
    }
}