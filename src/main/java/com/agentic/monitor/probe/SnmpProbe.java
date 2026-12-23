package com.agentic.monitor.probe;

import com.agentic.monitor.inventory.AssetConfig;

import java.util.Map;

/** SNMP 只读探针：返回结构化观测（含 asset/kind/ok/checked_at 或安全错误码）。 */
public interface SnmpProbe {

    Map<String, Object> probe(String asset, AssetConfig config);
}