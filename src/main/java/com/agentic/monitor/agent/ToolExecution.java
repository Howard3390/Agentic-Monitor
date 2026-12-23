package com.agentic.monitor.agent;

/** 单次工具调用的结果摘要与回填给模型的内容。 */
public record ToolExecution(
        boolean ok,
        String errorCode,
        String errorMessage,
        String modelContent,
        String asset,
        String displayName,
        String checkedAt,
        String kind,
        Long observationId,
        String loadedSkill,
        String resultSummary,
        long durationMs,
        boolean cached) {

    public ToolExecution withDuration(long millis) {
        return new ToolExecution(ok, errorCode, errorMessage, modelContent, asset, displayName, checkedAt, kind,
                observationId, loadedSkill, resultSummary, millis, cached);
    }

    public ToolExecution asCached() {
        return new ToolExecution(ok, errorCode, errorMessage, modelContent, asset, displayName, checkedAt, kind,
                observationId, loadedSkill, resultSummary, durationMs, true);
    }
}