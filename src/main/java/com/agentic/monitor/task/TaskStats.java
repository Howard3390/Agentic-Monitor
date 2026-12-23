package com.agentic.monitor.task;

/** 任务统计：用时、轮数、工具调用次数与 Token 用量（缺失时 usageKnown=false）。 */
public record TaskStats(
        Long durationMs,
        int rounds,
        int toolCallCount,
        Integer promptTokens,
        Integer completionTokens,
        Integer totalTokens,
        boolean usageKnown,
        Long modelDurationMs) {
}