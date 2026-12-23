package com.agentic.monitor.inventory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 清单中单个资产的已校验配置。 */
public final class AssetConfig {

    private final String name;
    private final String kind;
    private final String profile;
    private final String displayName;
    private final String description;
    private final String host;
    private final int port;
    private final String communityEnv;
    private final Map<String, String> checks;
    private final Map<String, ServiceSettings> services;

    public AssetConfig(String name, String kind, String profile, String displayName, String description,
                       String host, int port, String communityEnv, Map<String, String> checks,
                       Map<String, ServiceSettings> services) {
        this.name = name;
        this.kind = kind;
        this.profile = profile;
        this.displayName = (displayName == null || displayName.isBlank()) ? name : displayName;
        this.description = description == null ? "" : description;
        this.host = host;
        this.port = port;
        this.communityEnv = communityEnv;
        this.checks = Collections.unmodifiableMap(new LinkedHashMap<>(checks));
        this.services = Collections.unmodifiableMap(new LinkedHashMap<>(services));
    }

    public String name() {
        return name;
    }

    public String kind() {
        return kind;
    }

    public String profile() {
        return profile;
    }

    public boolean isLinuxHostProfile() {
        return "linux_host".equals(profile);
    }

    public String displayName() {
        return displayName;
    }

    public String description() {
        return description;
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public String communityEnv() {
        return communityEnv;
    }

    /** 普通 SNMP 模式的固定 OID 集合（label → 数值 OID），保持清单顺序。 */
    public Map<String, String> checks() {
        return checks;
    }

    public Map<String, ServiceSettings> services() {
        return services;
    }

    public List<String> serviceNames() {
        return List.copyOf(services.keySet());
    }

    public ServiceSettings service(String service) {
        return services.get(service);
    }
}