package com.agentic.monitor.probe;

import com.agentic.monitor.inventory.AssetConfig;
import com.agentic.monitor.inventory.ServiceSettings;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DockerProbeTest {

    private static Map<String, Object> ps(String name, String state) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("Names", name);
        row.put("Image", "image:" + name);
        row.put("State", state);
        row.put("Status", "Up 1 hour");
        return row;
    }

    private static Map<String, Object> stat(String name, String cpu, String memory, String percent, String pids) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("Name", name);
        row.put("CPUPerc", cpu);
        row.put("MemUsage", memory);
        row.put("MemPerc", percent);
        row.put("PIDs", pids);
        return row;
    }

    @Test
    void gibParsingMatchesLegacyBehaviour() {
        assertEquals(1.0, DockerOutputParser.gib("1024 MiB"));
        assertEquals(0.931, DockerOutputParser.gib("1GB"));
        assertEquals(0.047, DockerOutputParser.gib("48MiB"));
        assertEquals(0.25, DockerOutputParser.gib("256MiB"));
        assertEquals(0.5, DockerOutputParser.gib("512MiB"));
        assertNull(DockerOutputParser.gib(""));
        assertNull(DockerOutputParser.gib("bogus"));
        assertNull(DockerOutputParser.gib(null));
    }

    @Test
    void containerDetailsJoinStatsByName() {
        List<Map<String, Object>> containers = List.of(
                ps("web", "running"), ps("api", "running"), ps("legacy-worker", "exited"));
        List<Map<String, Object>> stats = List.of(
                stat("web", "0.15%", "48MiB / 1GiB", "4.69%", "12"),
                stat("api", "2.35%", "256MiB / 512MiB", "50.00%", "28"));
        Map<String, Object> result = DockerOutputParser.build("24.0.7", containers, stats);

        assertEquals("24.0.7", result.get("docker_version"));
        assertEquals(3, result.get("container_count"));
        assertEquals(2, result.get("running_count"));
        assertEquals(false, result.get("truncated"));
        List<?> items = (List<?>) result.get("containers");
        assertEquals(3, items.size());
        Map<?, ?> web = (Map<?, ?>) items.get(0);
        assertEquals("web", web.get("name"));
        assertEquals("image:web", web.get("image"));
        assertEquals("running", web.get("state"));
        assertEquals("0.15%", web.get("cpu_percent"));
        assertEquals(0.047, ((Number) web.get("memory_used_gib")).doubleValue());
        assertEquals(1.0, ((Number) web.get("memory_limit_gib")).doubleValue());
        assertEquals("4.69%", web.get("memory_percent"));
        assertEquals("12", web.get("pids"));
        Map<?, ?> api = (Map<?, ?>) items.get(1);
        assertEquals(0.25, ((Number) api.get("memory_used_gib")).doubleValue());
        assertEquals(0.5, ((Number) api.get("memory_limit_gib")).doubleValue());
        Map<?, ?> legacy = (Map<?, ?>) items.get(2);
        assertEquals("exited", legacy.get("state"));
        assertFalse(legacy.containsKey("cpu_percent"));
    }

    @Test
    void detailsAreBoundedToFiftyWhileCountsStayComplete() {
        List<Map<String, Object>> containers = new ArrayList<>();
        for (int index = 0; index < 51; index++) {
            containers.add(ps("c" + index, "running"));
        }
        Map<String, Object> result = DockerOutputParser.build("24.0.7", containers, List.of());
        assertEquals(51, result.get("container_count"));
        assertEquals(51, result.get("running_count"));
        assertEquals(50, ((List<?>) result.get("containers")).size());
        assertEquals(true, result.get("truncated"));
    }

    @Test
    void fixedCommandsAndLimitsMatchContract() {
        assertEquals(List.of(
                "docker version --format '{{.Server.Version}}'",
                "docker ps -a --format '{{json .}}'",
                "docker stats --no-stream --format '{{json .}}'"), SshDockerProbe.FIXED_COMMANDS);
        assertEquals(8000, SshDockerProbe.CONNECT_TIMEOUT_MS);
        assertEquals(20_000L, SshDockerProbe.COMMAND_TIMEOUT_MS);
        assertEquals(200_000, SshDockerProbe.OUTPUT_LIMIT_BYTES);
        assertEquals(200_000, DockerOutputParser.OUTPUT_LIMIT_BYTES);
    }

    @Test
    void jsonLinesRejectsInvalidOutput() {
        SshDockerProbe probe = new SshDockerProbe(name -> null, new ObjectMapper());
        List<Map<String, Object>> rows = probe.jsonLines("{\"Names\":\"web\",\"State\":\"running\"}\n\n{\"Names\":\"api\"}");
        assertEquals(2, rows.size());
        assertEquals("web", rows.get(0).get("Names"));
        DockerProbeException ex = assertThrows(DockerProbeException.class, () -> probe.jsonLines("not-json"));
        assertEquals("invalid_output", ex.getErrorCode());
        assertTrue(ex.getMessage().contains("docker check failed"));
    }

    @Test
    void serviceConnectionRequiresEnvAndMatchingHost() {
        Map<String, String> env = new HashMap<>();
        env.put("TEST_HOST", "192.0.2.10");
        env.put("TEST_PORT", "2223");
        env.put("TEST_USER", "root");
        env.put("TEST_PASSWORD", "s3cret-value");
        EnvProvider provider = env::get;
        AssetConfig asset = new AssetConfig("host", "snmp_v2c", "linux_host", null, "", "192.0.2.10", 161, "COMM",
                Map.of(), Map.of("docker", new ServiceSettings("TEST_HOST", "TEST_PORT", "TEST_USER", "TEST_PASSWORD")));

        ServiceConnection connection = ServiceConnection.resolve("host", asset, "docker", provider);
        assertEquals("192.0.2.10", connection.host());
        assertEquals(2223, connection.port());
        assertEquals("root", connection.user());
        assertEquals("s3cret-value", connection.password());

        env.put("TEST_HOST", "192.0.2.11");
        ProbeConfigException mismatch = assertThrows(ProbeConfigException.class,
                () -> ServiceConnection.resolve("host", asset, "docker", provider));
        assertEquals("host_mismatch", mismatch.getErrorCode());
        assertTrue(mismatch.getMessage().contains("TEST_HOST"));
        assertFalse(mismatch.getMessage().contains("s3cret-value"));

        env.put("TEST_HOST", "192.0.2.10");
        env.put("TEST_PORT", "not-a-port");
        ProbeConfigException port = assertThrows(ProbeConfigException.class,
                () -> ServiceConnection.resolve("host", asset, "docker", provider));
        assertEquals("invalid_port", port.getErrorCode());

        env.put("TEST_PORT", "70000");
        assertEquals("invalid_port", assertThrows(ProbeConfigException.class,
                () -> ServiceConnection.resolve("host", asset, "docker", provider)).getErrorCode());

        env.remove("TEST_USER");
        env.remove("TEST_PASSWORD");
        ProbeConfigException missing = assertThrows(ProbeConfigException.class,
                () -> ServiceConnection.resolve("host", asset, "docker", provider));
        assertEquals("missing_env", missing.getErrorCode());
        assertTrue(missing.getMessage().contains("TEST_USER"));
        assertTrue(missing.getMessage().contains("TEST_PASSWORD"));
        assertFalse(missing.getMessage().contains("s3cret-value"));

        ProbeConfigException notConfigured = assertThrows(ProbeConfigException.class,
                () -> ServiceConnection.resolve("host", asset, "mysql", provider));
        assertEquals("service_not_configured", notConfigured.getErrorCode());
    }
}