package com.agentic.monitor.task;

/** POST /api/tasks 的 202 响应。 */
public record TaskAccepted(String taskId, String sessionId, String status) {
}