package com.agentic.monitor.probe;

import java.util.List;
import java.util.Map;

/** SNMP 只读会话抽象：便于用固定夹具测试 LinuxHostReader，live 实现基于 SNMP4J。 */
public interface SnmpSession extends AutoCloseable {

    /**
     * SNMP GET：按请求顺序返回 OID → 文本值；不可用的 OID（NoSuchObject/NoSuchInstance/Null）值为 null。
     *
     * @throws SnmpException 超时、协议错误或响应不完整
     */
    Map<String, String> get(List<String> oids);

    /**
     * SNMP GETNEXT 遍历子树：返回数字后缀 → 文本值（最多 limit 行，按字典序）。
     *
     * @throws SnmpException 超时或协议错误
     */
    Map<Integer, String> walk(String prefix, int limit);

    @Override
    void close();
}