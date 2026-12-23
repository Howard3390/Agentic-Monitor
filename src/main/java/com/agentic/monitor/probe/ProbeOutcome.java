package com.agentic.monitor.probe;

import java.util.Map;

/** 探针执行结果：观测映射 + 是否已写入仓储及记录 id。 */
public record ProbeOutcome(Map<String, Object> observation, Long observationId, boolean recorded) {
}