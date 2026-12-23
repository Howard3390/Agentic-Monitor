package com.agentic.monitor.demo;

import com.agentic.monitor.probe.SnmpSession;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * demo 模式的 SNMP 会话夹具：用固定的标量 OID 与表行数据模拟设备，
 * 由真实的 LinuxHostReader 完成计算（CPU、内存、分区回退、网卡速率），
 * 因此 demo 结果同样来自公式与采样，而不是写死的最终观测。
 */
public class FixtureSnmpSession implements SnmpSession {

    private final Map<String, String> scalars = new HashMap<>();
    private final Map<String, LinkedHashMap<Integer, String>> walks = new HashMap<>();
    private final Map<String, long[]> counters = new HashMap<>();

    public FixtureSnmpSession scalar(String oid, Object value) {
        scalars.put(oid, value == null ? null : String.valueOf(value));
        return this;
    }

    public FixtureSnmpSession walk(String prefix, Map<Integer, String> rows) {
        walks.put(prefix, new LinkedHashMap<>(rows));
        return this;
    }

    /** 模拟 64 位流量计数器：第一次读取返回 base，之后每次增加 increment。 */
    public FixtureSnmpSession counter(String oid, long base, long increment) {
        counters.put(oid, new long[]{base, increment, 0});
        return this;
    }

    @Override
    public Map<String, String> get(List<String> oids) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String oid : oids) {
            long[] counter = counters.get(oid);
            if (counter != null) {
                long value = counter[0] + counter[1] * counter[2];
                counter[2]++;
                result.put(oid, String.valueOf(value));
            } else {
                result.put(oid, scalars.get(oid));
            }
        }
        return result;
    }

    @Override
    public Map<Integer, String> walk(String prefix, int limit) {
        Map<Integer, String> rows = walks.get(prefix);
        Map<Integer, String> result = new LinkedHashMap<>();
        if (rows == null) {
            return result;
        }
        int count = 0;
        for (Map.Entry<Integer, String> entry : rows.entrySet()) {
            if (count++ >= limit) {
                break;
            }
            result.put(entry.getKey(), entry.getValue());
        }
        return result;
    }

    @Override
    public void close() {
        // 夹具无资源需要释放
    }
}