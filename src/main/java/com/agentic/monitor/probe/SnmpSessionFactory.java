package com.agentic.monitor.probe;

/** 创建 SNMP 会话；live 默认打开 SNMP4J 会话，测试可注入固定会话。 */
@FunctionalInterface
public interface SnmpSessionFactory {

    SnmpSession open(String host, int port, String community);
}