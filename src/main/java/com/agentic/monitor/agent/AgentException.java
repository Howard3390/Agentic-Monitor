package com.agentic.monitor.agent;

/** Agent 循环的明确终止原因：安全错误码 + 脱敏消息。 */
public class AgentException extends RuntimeException {

    private final String errorCode;

    public AgentException(String errorCode, String safeMessage) {
        super(safeMessage);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}