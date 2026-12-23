package com.agentic.monitor.task;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/** 任务事件：taskId、递增 seq、UTC 时间、公开摘要与结构化细节（不含凭据）。 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record TaskEvent(
        String taskId,
        long seq,
        String type,
        String timestamp,
        String summary,
        Map<String, Object> detail) {

    public static final String TASK_STARTED = "task.started";
    public static final String SKILL_LOADED = "skill.loaded";
    public static final String TOOL_STARTED = "tool.started";
    public static final String TOOL_COMPLETED = "tool.completed";
    public static final String TOOL_FAILED = "tool.failed";
    public static final String TASK_FINISHED = "task.finished";
}