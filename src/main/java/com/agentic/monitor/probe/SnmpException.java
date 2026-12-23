package com.agentic.monitor.probe;

/** SNMP 请求失败；消息仅为协议级安全描述，不包含 community 或原始异常。 */
public class SnmpException extends RuntimeException {

    private final String errorCode;

    public SnmpException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}