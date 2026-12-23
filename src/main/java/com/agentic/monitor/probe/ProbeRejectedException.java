package com.agentic.monitor.probe;

/** 探针被限流或并发配额拒绝；携带安全错误码，随时可重试。 */
public class ProbeRejectedException extends RuntimeException {

    private final String errorCode;

    public ProbeRejectedException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}