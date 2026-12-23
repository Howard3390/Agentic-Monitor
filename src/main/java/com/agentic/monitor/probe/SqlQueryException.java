package com.agentic.monitor.probe;

/** SQL 执行失败；只保留安全分类与 SQLState，不携带原始异常消息或 SQL 文本。 */
public class SqlQueryException extends RuntimeException {

    private final String sqlState;

    public SqlQueryException(String safeMessage, String sqlState) {
        super(safeMessage);
        this.sqlState = sqlState;
    }

    public String getSqlState() {
        return sqlState;
    }
}