package com.agentic.monitor.api;

import org.springframework.http.HttpStatus;

/** API 业务异常：统一转换为 {errorCode, message, taskId?}。 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String errorCode;
    private final String taskId;

    public ApiException(HttpStatus status, String errorCode, String message) {
        this(status, errorCode, message, null);
    }

    public ApiException(HttpStatus status, String errorCode, String message, String taskId) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
        this.taskId = taskId;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getTaskId() {
        return taskId;
    }
}