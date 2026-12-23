package com.agentic.monitor.probe;

/** Docker 探针固定命令失败：携带安全错误码与脱敏消息。 */
public class DockerProbeException extends RuntimeException {

    private final String errorCode;

    public DockerProbeException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}