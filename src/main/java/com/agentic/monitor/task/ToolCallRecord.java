package com.agentic.monitor.task;

import java.time.Instant;

/** 工具调用审计记录：taskId、轮次、callId、名称、资产、耗时与结果状态。 */
public record ToolCallRecord(
        String taskId,
        int round,
        String callId,
        String toolName,
        String asset,
        Instant startedAt,
        long durationMs,
        String status,
        String errorCode,
        String summary) {
}