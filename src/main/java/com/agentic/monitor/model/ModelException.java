package com.agentic.monitor.model;

/** 模型调用失败：只携带安全错误码与脱敏消息，不包含原始异常或响应体。 */
public class ModelException extends RuntimeException {

    private final String errorCode;

    public ModelException(String errorCode, String safeMessage) {
        super(safeMessage);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}