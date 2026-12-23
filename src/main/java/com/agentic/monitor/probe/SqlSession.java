package com.agentic.monitor.probe;

import java.util.List;

/** 只读 SQL 会话抽象：live 实现使用 JDBC，测试可提供固定游标结果。 */
public interface SqlSession extends AutoCloseable {

    /** 执行固定参数的只读查询（SQL 全部来自探针内部常量，不接受外部 SQL）。 */
    List<Row> query(String sql, List<Object> params);

    @Override
    void close();

    /** 一行结果，按列序号（从 0 开始）访问。 */
    interface Row {
        Object get(int index);
    }
}