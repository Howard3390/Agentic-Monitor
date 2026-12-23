package com.agentic.monitor.probe;

/** 探针连接配置无效（缺少环境变量、主机不匹配、端口非法等）。消息只含变量名，不含变量值。 */
public class ProbeConfigException extends RuntimeException {

    private final String errorCode;

    public ProbeConfigException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}