package com.agentic.monitor.probe;

import com.agentic.monitor.inventory.AssetConfig;

import java.util.Map;

/** Docker 只读探针（固定命令，经 SSH 执行）。 */
public interface DockerProbe {

    Map<String, Object> probe(String asset, AssetConfig config);
}