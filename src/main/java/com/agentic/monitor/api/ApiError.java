package com.agentic.monitor.api;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 统一错误返回：errorCode、message 与可用的 taskId。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiError(String errorCode, String message, String taskId) {
}