package com.agentic.monitor.inventory;

/** 资产清单解析或资产解析失败。消息不包含任何凭据值。 */
public class InventoryException extends RuntimeException {

    private final String errorCode;

    public InventoryException(String message) {
        this("invalid_inventory", message);
    }

    public InventoryException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}