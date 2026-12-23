package com.agentic.monitor.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 解析并严格校验资产清单，校验规则与旧项目 inventory.py 保持一致。 */
public final class InventoryLoader {

    private static final Pattern ENV_NAME = Pattern.compile("^[A-Z_][A-Z0-9_]*$");
    private static final Pattern NUMERIC_OID = Pattern.compile("^\\d+(?:\\.\\d+)+$");
    private static final Set<String> SERVICE_KEYS = Set.of("host_env", "port_env", "user_env", "password_env");
    private static final Set<String> SERVICE_NAMES = Set.of("docker", "mysql");

    private InventoryLoader() {
    }

    public static AssetRegistry load(Path path, ObjectMapper objectMapper) {
        if (path == null || !Files.isRegularFile(path)) {
            throw new InventoryException("Inventory not found: " + path
                    + ". Copy inventory.example.json to inventory.json.");
        }
        try (InputStream in = Files.newInputStream(path)) {
            return load(in, objectMapper, path.toString());
        } catch (IOException ex) {
            throw new InventoryException("Cannot read inventory: " + path);
        }
    }

    public static AssetRegistry loadClasspath(String resource, ObjectMapper objectMapper) {
        InputStream in = InventoryLoader.class.getClassLoader().getResourceAsStream(resource);
        if (in == null) {
            throw new InventoryException("Inventory not found on classpath: " + resource);
        }
        try (InputStream stream = in) {
            return load(stream, objectMapper, "classpath:" + resource);
        } catch (IOException ex) {
            throw new InventoryException("Cannot read inventory: classpath:" + resource);
        }
    }

    public static AssetRegistry load(InputStream in, ObjectMapper objectMapper, String source) {
        JsonNode raw;
        try {
            raw = objectMapper.readTree(in);
        } catch (IOException ex) {
            throw new InventoryException("Invalid inventory JSON: " + source);
        }
        if (raw == null || !raw.isObject()) {
            throw new InventoryException("Inventory must contain a non-empty 'assets' object");
        }
        JsonNode assetsNode = raw.get("assets");
        if (assetsNode == null || !assetsNode.isObject() || assetsNode.isEmpty()) {
            throw new InventoryException("Inventory must contain a non-empty 'assets' object");
        }
        Map<String, AssetConfig> assets = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = assetsNode.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String name = entry.getKey();
            JsonNode config = entry.getValue();
            if (name == null || name.isBlank() || config == null || !config.isObject()) {
                throw new InventoryException("Each asset needs a non-empty name and an object configuration");
            }
            assets.put(name, parseAsset(name, config));
        }
        return new AssetRegistry(assets);
    }

    private static AssetConfig parseAsset(String name, JsonNode config) {
        JsonNode kindNode = config.get("kind");
        String kind = kindNode != null && kindNode.isTextual() ? kindNode.asText() : null;
        if (!"snmp_v2c".equals(kind)) {
            throw new InventoryException(name + ": unsupported kind " + (kind == null ? "null" : "'" + kind + "'"));
        }

        String host = requireText(config, "host");
        if (host == null || host.isBlank()) {
            throw new InventoryException(name + ": host is required");
        }

        int port = 161;
        JsonNode portNode = config.get("port");
        if (portNode != null && !portNode.isNull()) {
            if (!portNode.isIntegralNumber() || !portNode.canConvertToInt()
                    || portNode.asInt() < 1 || portNode.asInt() > 65535) {
                throw new InventoryException(name + ": port must be between 1 and 65535");
            }
            port = portNode.asInt();
        }

        JsonNode communityNode = config.get("community_env");
        String communityEnv = communityNode != null && communityNode.isTextual() ? communityNode.asText() : null;
        if (communityEnv == null || !ENV_NAME.matcher(communityEnv).matches()) {
            throw new InventoryException(name + ": community_env must name an environment variable");
        }

        String profile = null;
        JsonNode profileNode = config.get("profile");
        if (profileNode != null && !profileNode.isNull()) {
            if (!profileNode.isTextual() || !"linux_host".equals(profileNode.asText())) {
                throw new InventoryException(name + ": unsupported SNMP profile '" + profileNode.asText() + "'");
            }
            profile = profileNode.asText();
        }

        JsonNode checksNode = config.get("checks");
        Map<String, String> checks = new LinkedHashMap<>();
        if (profile == null) {
            if (checksNode == null || !checksNode.isObject() || checksNode.isEmpty() || checksNode.size() > 20) {
                throw new InventoryException(name + ": checks must contain 1 to 20 named OIDs");
            }
        } else if (checksNode != null && !checksNode.isNull()) {
            if (!checksNode.isObject() || checksNode.size() > 20) {
                throw new InventoryException(name + ": checks must contain at most 20 named OIDs");
            }
        }
        if (checksNode != null && !checksNode.isNull()) {
            if (!checksNode.isObject()) {
                throw new InventoryException(name + ": checks must map names to numeric OIDs");
            }
            Iterator<Map.Entry<String, JsonNode>> checkFields = checksNode.fields();
            while (checkFields.hasNext()) {
                Map.Entry<String, JsonNode> item = checkFields.next();
                String label = item.getKey();
                JsonNode oidNode = item.getValue();
                if (label == null || label.isBlank() || oidNode == null || !oidNode.isTextual()
                        || !NUMERIC_OID.matcher(oidNode.asText()).matches()) {
                    throw new InventoryException(name + ": checks must map names to numeric OIDs");
                }
                checks.put(label, oidNode.asText());
            }
        }

        Map<String, ServiceSettings> services = new LinkedHashMap<>();
        JsonNode servicesNode = config.get("services");
        if (servicesNode != null && !servicesNode.isNull()) {
            if (!servicesNode.isObject()) {
                throw new InventoryException(name + ": services may only contain docker and mysql");
            }
            Iterator<Map.Entry<String, JsonNode>> serviceFields = servicesNode.fields();
            while (serviceFields.hasNext()) {
                Map.Entry<String, JsonNode> serviceEntry = serviceFields.next();
                String service = serviceEntry.getKey();
                JsonNode settings = serviceEntry.getValue();
                if (!SERVICE_NAMES.contains(service)) {
                    throw new InventoryException(name + ": services may only contain docker and mysql");
                }
                if (settings == null || !settings.isObject() || settings.size() != SERVICE_KEYS.size()) {
                    throw new InventoryException(name + ": " + service + " needs four environment variable names");
                }
                for (String key : SERVICE_KEYS) {
                    JsonNode value = settings.get(key);
                    if (value == null || !value.isTextual()
                            || !ENV_NAME.matcher(value.asText()).matches()) {
                        throw new InventoryException(name + ": " + service
                                + " needs four environment variable names");
                    }
                }
                Iterator<String> fieldNames = settings.fieldNames();
                while (fieldNames.hasNext()) {
                    String key = fieldNames.next();
                    if (!SERVICE_KEYS.contains(key)) {
                        throw new InventoryException(name + ": " + service
                                + " needs four environment variable names");
                    }
                }
                services.put(service, new ServiceSettings(
                        settings.get("host_env").asText(),
                        settings.get("port_env").asText(),
                        settings.get("user_env").asText(),
                        settings.get("password_env").asText()));
            }
        }

        String displayName = optionalText(config, "display_name");
        String description = optionalText(config, "description");
        return new AssetConfig(name, kind, profile, displayName, description, host, port,
                communityEnv, checks, services);
    }

    private static String requireText(JsonNode config, String field) {
        JsonNode node = config.get(field);
        return node != null && node.isTextual() ? node.asText() : null;
    }

    private static String optionalText(JsonNode config, String field) {
        JsonNode node = config.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new InventoryException(field + " must be a string");
        }
        return node.asText();
    }
}