package com.agentic.monitor.inventory;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoryTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void loadsSanitizedExampleInventory() {
        AssetRegistry registry = InventoryLoader.load(Path.of("inventory.example.json"), mapper);
        AssetConfig asset = registry.get("example-linux");
        assertEquals("snmp_v2c", asset.kind());
        assertEquals("192.0.2.20", asset.host());
        assertEquals(161, asset.port());
        assertEquals("linux_host", asset.profile());
        assertEquals("LINUX_SNMP_COMMUNITY", asset.communityEnv());
        assertEquals(List.of("docker", "mysql"), asset.serviceNames());
        assertEquals("MONITOR_SSH_HOST", asset.service("docker").hostEnv());
        assertEquals("MONITOR_MYSQL_PASSWORD", asset.service("mysql").passwordEnv());

        // 脱敏列表只包含公开字段，不泄露环境变量名
        String publicJson = mapper.valueToTree(registry.publicList()).toString();
        assertTrue(publicJson.contains("Linux 主机（示例）"));
        assertFalse(publicJson.contains("LINUX_SNMP_COMMUNITY"));
        assertFalse(publicJson.contains("password_env"));
    }

    @Test
    void inventoryRejectsRemovedHttpAssetKind(@TempDir Path dir) throws Exception {
        Path path = write(dir, "{\"assets\":{\"web\":{\"kind\":\"http\",\"url\":\"https://example.com/\"}}}");
        InventoryException ex = assertThrows(InventoryException.class, () -> InventoryLoader.load(path, mapper));
        assertTrue(ex.getMessage().contains("unsupported kind"));
    }

    @Test
    void invalidServiceConfigurationIsRejected(@TempDir Path dir) throws Exception {
        Path path = write(dir, "{\"assets\":{\"bad\":{\"kind\":\"snmp_v2c\",\"host\":\"192.0.2.10\","
                + "\"community_env\":\"SNMP_COMMUNITY\",\"profile\":\"linux_host\","
                + "\"services\":{\"docker\":{\"password\":\"secret\"}}}}}");
        assertThrows(InventoryException.class, () -> InventoryLoader.load(path, mapper));
    }

    @Test
    void validatesPortsEnvNamesOidsAndServices(@TempDir Path dir) throws Exception {
        assertThrows(InventoryException.class, () -> InventoryLoader.load(write(dir, a(
                "\"kind\":\"snmp_v2c\",\"host\":\"192.0.2.10\",\"community_env\":\"COMM\",\"port\":0")), mapper));
        assertThrows(InventoryException.class, () -> InventoryLoader.load(write(dir, a(
                "\"kind\":\"snmp_v2c\",\"host\":\"192.0.2.10\",\"community_env\":\"COMM\",\"port\":70000")), mapper));
        assertThrows(InventoryException.class, () -> InventoryLoader.load(write(dir, a(
                "\"kind\":\"snmp_v2c\",\"host\":\"192.0.2.10\",\"community_env\":\"lower_case\"")), mapper));
        assertThrows(InventoryException.class, () -> InventoryLoader.load(write(dir, a(
                "\"kind\":\"snmp_v2c\",\"host\":\"192.0.2.10\",\"community_env\":\"COMM\"")), mapper));
        assertThrows(InventoryException.class, () -> InventoryLoader.load(write(dir, a(
                "\"kind\":\"snmp_v2c\",\"host\":\"192.0.2.10\",\"community_env\":\"COMM\","
                        + "\"checks\":{\"sys\":\"not-an-oid\"}")), mapper));
        assertThrows(InventoryException.class, () -> InventoryLoader.load(write(dir, a(
                "\"kind\":\"snmp_v2c\",\"host\":\"192.0.2.10\",\"community_env\":\"COMM\","
                        + "\"profile\":\"windows\"")), mapper));
        assertThrows(InventoryException.class, () -> InventoryLoader.load(write(dir, a(
                "\"kind\":\"snmp_v2c\",\"host\":\"192.0.2.10\",\"community_env\":\"COMM\","
                        + "\"profile\":\"linux_host\",\"services\":{\"redis\":{}}")), mapper));
        assertThrows(InventoryException.class, () -> InventoryLoader.load(write(dir, "{\"assets\":{}}"), mapper));
        assertThrows(InventoryException.class, () -> InventoryLoader.load(dir.resolve("missing.json"), mapper));
    }

    @Test
    void plainChecksMustContainOneToTwentyOids(@TempDir Path dir) throws Exception {
        StringBuilder checks = new StringBuilder();
        for (int index = 0; index < 21; index++) {
            if (index > 0) {
                checks.append(',');
            }
            checks.append("\"label").append(index).append("\":\"1.3.6.1.2.1.1.").append(index).append(".0\"");
        }
        Path path = write(dir, a("\"kind\":\"snmp_v2c\",\"host\":\"192.0.2.10\",\"community_env\":\"COMM\","
                + "\"checks\":{" + checks + "}"));
        assertThrows(InventoryException.class, () -> InventoryLoader.load(path, mapper));
    }

    @Test
    void resolvesUniqueIpAndRejectsAmbiguousOrUnknown() {
        AssetRegistry registry = new AssetRegistry(new java.util.LinkedHashMap<>() {{
            put("a", asset("a", "192.0.2.20"));
            put("b", asset("b", "192.0.2.21"));
            put("c", asset("c", "192.0.2.21"));
        }});
        assertEquals("a", registry.resolve("192.0.2.20"));
        assertEquals("a", registry.resolve("a"));
        InventoryException ambiguous = assertThrows(InventoryException.class, () -> registry.resolve("192.0.2.21"));
        assertEquals("ambiguous_asset", ambiguous.getErrorCode());
        assertTrue(ambiguous.getMessage().contains("请使用资产名"));
        InventoryException unknown = assertThrows(InventoryException.class, () -> registry.resolve("192.0.2.99"));
        assertEquals("unknown_asset", unknown.getErrorCode());
        assertThrows(InventoryException.class, () -> registry.resolve(""));
    }

    private static AssetConfig asset(String name, String host) {
        return new AssetConfig(name, "snmp_v2c", null, name, "", host, 161, "COMM",
                java.util.Map.of(), java.util.Map.of());
    }

    private static String a(String fields) {
        return "{\"assets\":{\"host\":{" + fields + "}}}";
    }

    private Path write(Path dir, String json) throws Exception {
        Path path = dir.resolve("inventory.json");
        Files.writeString(path, json, StandardCharsets.UTF_8);
        return path;
    }
}