package com.agentic.monitor.probe;

/** 只读探针种类：对外 URL 使用 snmp/docker/mysql，观测 kind 中 SNMP 沿用旧值 snmp_v2c。 */
public enum ProbeKind {
    SNMP("snmp", "snmp_v2c"),
    DOCKER("docker", "docker"),
    MYSQL("mysql", "mysql");

    private final String apiName;
    private final String observationKind;

    ProbeKind(String apiName, String observationKind) {
        this.apiName = apiName;
        this.observationKind = observationKind;
    }

    public String apiName() {
        return apiName;
    }

    public String observationKind() {
        return observationKind;
    }

    public static ProbeKind fromApiName(String value) {
        if (value == null) {
            return null;
        }
        for (ProbeKind kind : values()) {
            if (kind.apiName.equalsIgnoreCase(value)) {
                return kind;
            }
        }
        return null;
    }

    public static ProbeKind fromObservationKind(String value) {
        if (value == null) {
            return null;
        }
        for (ProbeKind kind : values()) {
            if (kind.observationKind.equals(value) || kind.apiName.equalsIgnoreCase(value)) {
                return kind;
            }
        }
        return null;
    }
}