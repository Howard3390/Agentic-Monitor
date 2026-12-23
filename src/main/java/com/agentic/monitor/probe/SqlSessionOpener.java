package com.agentic.monitor.probe;

/** 打开只读 SQL 会话；live 使用 DriverManager + MySQL Connector/J，测试可注入假会话。 */
@FunctionalInterface
public interface SqlSessionOpener {

    SqlSession open(ServiceConnection connection) throws Exception;
}