package com.agentic.monitor.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveConfigurationTest {

    private static MockEnvironment completeEnv() {
        return new MockEnvironment()
                .withProperty("MODEL_API_KEY", "test-key")
                .withProperty("MODEL_BASE_URL", "https://model.example.com/v1")
                .withProperty("MODEL_NAME", "example-model")
                .withProperty("APP_DB_URL", "jdbc:mysql://127.0.0.1:3306/agentic_monitor")
                .withProperty("APP_DB_USER", "app")
                .withProperty("APP_DB_PASSWORD", "app-password");
    }

    @Test
    void missingLiveConfigurationFailsFastWithExplicitList() {
        MockEnvironment environment = new MockEnvironment();
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new LiveConfiguration(environment));
        assertTrue(ex.getMessage().contains("MODEL_API_KEY"));
        assertTrue(ex.getMessage().contains("MODEL_BASE_URL"));
        assertTrue(ex.getMessage().contains("APP_DB_URL"));
        assertTrue(ex.getMessage().contains("不会回退到模拟数据"));
    }

    @Test
    void modelBaseUrlMustUseHttps() {
        MockEnvironment environment = completeEnv().withProperty("MODEL_BASE_URL", "http://model.example.com/v1");
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> LiveConfiguration.validate(environment));
        assertTrue(ex.getMessage().contains("HTTPS"));
    }

    @Test
    void completeHttpsConfigurationPassesValidation() {
        LiveConfiguration.validate(completeEnv());
        LiveConfiguration.validate(completeEnv().withProperty("MODEL_BASE_URL", "https://api.example.com"));
    }

    @Test
    void dotEnvParserHandlesCommentsExportQuotesAndEmptyValues(@TempDir Path dir) throws Exception {
        Path file = dir.resolve(".env");
        Files.writeString(file, """
                # comment
                MODEL_NAME=example-model
                export MODEL_API_KEY="quoted-key"
                MODEL_BASE_URL='https://model.example.com/v1'
                EMPTY_VALUE=
                APP_DB_URL=jdbc:mysql://127.0.0.1:3306/agentic_monitor?useSSL=false&characterEncoding=utf8

                INVALID_LINE_WITHOUT_EQUALS
                """, StandardCharsets.UTF_8);
        Map<String, Object> values = DotEnvEnvironmentPostProcessor.parse(file);
        assertEquals("example-model", values.get("MODEL_NAME"));
        assertEquals("quoted-key", values.get("MODEL_API_KEY"));
        assertEquals("https://model.example.com/v1", values.get("MODEL_BASE_URL"));
        assertEquals("", values.get("EMPTY_VALUE"));
        assertEquals("jdbc:mysql://127.0.0.1:3306/agentic_monitor?useSSL=false&characterEncoding=utf8",
                values.get("APP_DB_URL"));
        assertFalse(values.containsKey("INVALID_LINE_WITHOUT_EQUALS"));
        assertFalse(values.containsKey("# comment"));
    }

    @Test
    void dotEnvPrecedenceSitsBetweenEnvironmentAndApplicationConfig(@TempDir Path dir) throws Exception {
        Path envFile = dir.resolve("dotenv-test");
        Files.writeString(envFile, """
                PRECEDENCE_KEY=from-dotenv
                ONLY_IN_DOTENV=dotenv-value
                """, StandardCharsets.UTF_8);
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addLast(new MapPropertySource("applicationConfig", Map.of(
                "PRECEDENCE_KEY", "from-application-yml",
                "ONLY_IN_YML", "yml-value",
                "APP_ENV_FILE", envFile.toString())));
        new DotEnvEnvironmentPostProcessor().postProcessEnvironment(environment, null);

        // .env 覆盖 application*.yml 默认值
        assertEquals("from-dotenv", environment.getProperty("PRECEDENCE_KEY"));
        assertEquals("dotenv-value", environment.getProperty("ONLY_IN_DOTENV"));
        assertEquals("yml-value", environment.getProperty("ONLY_IN_YML"));

        // 系统属性/环境变量（优先级高于 .env）可覆盖 .env
        System.setProperty("PRECEDENCE_KEY", "from-os");
        try {
            assertEquals("from-os", environment.getProperty("PRECEDENCE_KEY"));
        } finally {
            System.clearProperty("PRECEDENCE_KEY");
        }

        // 缺失的 .env 文件不会报错
        StandardEnvironment second = new StandardEnvironment();
        second.getPropertySources().addLast(new MapPropertySource("applicationConfig", Map.of(
                "APP_ENV_FILE", dir.resolve("missing.env").toString())));
        new DotEnvEnvironmentPostProcessor().postProcessEnvironment(second, null);
        assertEquals(null, second.getProperty("ONLY_IN_DOTENV"));
    }
}