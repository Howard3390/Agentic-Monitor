package com.agentic.monitor.probe;

import com.agentic.monitor.inventory.AssetConfig;

import java.util.Map;

/** MySQL 只读探针（固定查询，不接收自定义 SQL）。 */
public interface MySqlProbe {

    Map<String, Object> probe(String asset, AssetConfig config);
}