package com.agentic.monitor.task;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/** GET /api/tasks/{taskId} 与取消接口的返回视图。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TaskView(
        String taskId,
        String sessionId,
        String question,
        String status,
        String createdAt,
        String startedAt,
        String finishedAt,
        String model,
        boolean demo,
        int rounds,
        String answer,
        String errorCode,
        String errorMessage,
        TaskStats stats,
        List<TaskEvent> events,
        List<Map<String, Object>> observations) {
}