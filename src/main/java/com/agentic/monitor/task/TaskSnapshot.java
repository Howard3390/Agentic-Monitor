package com.agentic.monitor.task;

import java.time.Instant;

/** 任务持久化记录（同时用于数据库读写与状态恢复）。 */
public record TaskSnapshot(
        String id,
        String sessionId,
        String question,
        TaskStatus status,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt,
        String model,
        int rounds,
        Integer promptTokens,
        Integer completionTokens,
        Integer totalTokens,
        boolean usageKnown,
        Long modelDurationMs,
        String errorCode,
        String errorMessage,
        String answer,
        String observationRefsJson) {
}