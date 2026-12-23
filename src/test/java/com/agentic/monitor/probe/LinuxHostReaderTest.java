package com.agentic.monitor.probe;

import org.junit.jupiter.api.Test;

import static com.agentic.monitor.probe.LinuxHostReader.CPU_IDLE;
import static com.agentic.monitor.probe.LinuxHostReader.DISK_AVAIL;
import static com.agentic.monitor.probe.LinuxHostReader.DISK_INODE_PERCENT;
import static com.agentic.monitor.probe.LinuxHostReader.DISK_PATH;
import static com.agentic.monitor.probe.LinuxHostReader.DISK_USED_PERCENT;
import static com.agentic.monitor.probe.LinuxHostReader.HR_DESCR;
import static com.agentic.monitor.probe.LinuxHostReader.HR_SIZE;
import static com.agentic.monitor.probe.LinuxHostReader.HR_UNITS;
import static com.agentic.monitor.probe.LinuxHostReader.HR_USED;
import static com.agentic.monitor.probe.LinuxHostReader.IF_IN;
import static com.agentic.monitor.probe.LinuxHostReader.IF_NAME;
import static com.agentic.monitor.probe.LinuxHostReader.IF_OUT;
import static com.agentic.monitor.probe.LinuxHostReader.IF_STATUS;
import static com.agentic.monitor.probe.LinuxHostReader.MEM_AVAILABLE;
import static com.agentic.monitor.probe.LinuxHostReader.MEM_FREE;
import static com.agentic.monitor.probe.LinuxHostReader.MEM_TOTAL;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LinuxHostReaderTest {

    /** 可控时间源：sleep 推进固定纳秒数，便于验证"按实际耗时"计算网卡速率。 */
    static final class FakeTime implements LinuxHostReader.TimeSource {
        long nanos = 0;
        final long advancePerSleep;

        FakeTime(long advancePerSleep) {
            this.advancePerSleep = advancePerSleep;
        }

        @Override
        public long nanoTime() {
            return nanos;
        }

        @Override
        public void sleep(long millis) {
            nanos += advancePerSleep;
        }
    }

    static class ReaderSession implements SnmpSession {
        int networkCalls = 0;
        boolean decreasing = false;
        boolean missingRxCounter = false;
        boolean missingAvailable = false;
        boolean timeout = false;
        boolean noMetrics = false;
        int walkDelayMillis = 0;
        final Map<Integer, String> interfaces = new LinkedHashMap<>(Map.of(2, "eth0"));
        final List<Integer> walkLimits = new ArrayList<>();

        @Override
        public Map<String, String> get(List<String> oids) {
            if (timeout) {
                throw new SnmpException("snmp_timeout", "SNMP request timed out");
            }
            Map<String, String> out = new LinkedHashMap<>();
            if (oids.contains(CPU_IDLE)) {
                if (noMetrics) {
                    for (String oid : oids) {
                        out.put(oid, null);
                    }
                    return out;
                }
                out.put(CPU_IDLE, "99");
                out.put(MEM_TOTAL, String.valueOf(4L * 1024 * 1024));
                out.put(MEM_FREE, String.valueOf(1024L * 1024));
                out.put(MEM_AVAILABLE, missingAvailable ? null : String.valueOf(2L * 1024 * 1024));
                return out;
            }
            if (oids.get(0).startsWith(DISK_AVAIL)) {
                out.put(DISK_AVAIL + ".3", String.valueOf(2L * 1024 * 1024));
                out.put(DISK_USED_PERCENT + ".3", "50");
                out.put(DISK_INODE_PERCENT + ".3", "10");
                return out;
            }
            networkCalls++;
            for (String oid : oids) {
                if (oid.startsWith(IF_STATUS)) {
                    out.put(oid, "1");
                } else if (oid.startsWith(IF_IN)) {
                    if (missingRxCounter) {
                        out.put(oid, null);
                    } else if (decreasing) {
                        out.put(oid, String.valueOf(1000L - networkCalls * 100L));
                    } else {
                        out.put(oid, String.valueOf(1000L + networkCalls * 100L));
                    }
                } else if (oid.startsWith(IF_OUT)) {
                    if (decreasing) {
                        out.put(oid, String.valueOf(2000L - networkCalls * 200L));
                    } else {
                        out.put(oid, String.valueOf(2000L + networkCalls * 200L));
                    }
                }
            }
            return out;
        }

        @Override
        public Map<Integer, String> walk(String prefix, int limit) {
            walkLimits.add(limit);
            if (walkDelayMillis > 0) {
                try {
                    Thread.sleep(walkDelayMillis);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new ProbeInterruptedException();
                }
            }
            if (prefix.equals(DISK_PATH)) {
                return noMetrics ? Map.of() : Map.of(3, "/");
            }
            if (prefix.equals(IF_NAME)) {
                return noMetrics ? Map.of() : interfaces;
            }
            return Map.of();
        }

        @Override
        public void close() {
        }
    }

    static class FallbackSession extends ReaderSession {
        @Override
        public Map<Integer, String> walk(String prefix, int limit) {
            walkLimits.add(limit);
            if (prefix.equals(DISK_PATH)) {
                return Map.of();
            }
            if (prefix.equals(HR_DESCR)) {
                return new LinkedHashMap<>(Map.of(11, "Available memory", 34, "/"));
            }
            return Map.of();
        }

        @Override
        public Map<String, String> get(List<String> oids) {
            if (oids.get(0).equals(HR_UNITS + ".34")) {
                Map<String, String> out = new LinkedHashMap<>();
                out.put(HR_UNITS + ".34", "4096");
                out.put(HR_SIZE + ".34", "262144");
                out.put(HR_USED + ".34", "65536");
                return out;
            }
            return super.get(oids);
        }
    }

    private static Number num(Object value) {
        return (Number) value;
    }

    @Test
    void linuxProfileDiscoversRowsAndCalculatesValues() {
        ReaderSession session = new ReaderSession();
        FakeTime time = new FakeTime(2_000_000_000L); // sleep 推进 2 秒
        LinuxHostReader reader = new LinuxHostReader(1000, time);
        Map<String, Object> result = reader.inspect("192.0.2.20", 161, session, "test-only");

        assertTrue((Boolean) result.get("ok"));
        assertEquals("linux_snmp", result.get("kind"));
        assertEquals("192.0.2.20", result.get("host"));
        assertEquals(161, result.get("port"));
        assertEquals(true, ((Map<?, ?>) result.get("connectivity")).get("snmp_reachable"));

        Map<?, ?> cpu = (Map<?, ?>) result.get("cpu");
        assertEquals(1L, num(cpu.get("utilization_percent")).longValue());
        assertEquals(99L, num(cpu.get("idle_percent")).longValue());
        assertEquals("约过去一分钟", cpu.get("window"));

        Map<?, ?> memory = (Map<?, ?>) result.get("memory");
        assertEquals(4.0, num(memory.get("total_gib")).doubleValue());
        assertEquals(1.0, num(memory.get("free_gib")).doubleValue());
        assertEquals(2.0, num(memory.get("available_gib")).doubleValue());
        assertEquals(25.0, num(memory.get("free_percent")).doubleValue());
        assertEquals(50.0, num(memory.get("available_percent")).doubleValue());
        assertFalse(memory.containsKey("total_kb"));

        List<?> disks = (List<?>) result.get("disks");
        Map<?, ?> disk = (Map<?, ?>) disks.get(0);
        assertEquals("/", disk.get("path"));
        assertEquals(2.0, num(disk.get("available_gib")).doubleValue());
        assertEquals(50L, num(disk.get("used_percent")).longValue());
        assertEquals(10L, num(disk.get("inode_used_percent")).longValue());
        assertEquals("dskTable", disk.get("source"));
        assertFalse(disk.containsKey("available_kb"));

        List<?> interfaces = (List<?>) result.get("interfaces");
        assertEquals(1, interfaces.size());
        Map<?, ?> nic = (Map<?, ?>) interfaces.get(0);
        assertEquals("eth0", nic.get("name"));
        assertEquals(true, nic.get("up"));
        // 两次读数差 100 字节、实际耗时 2 秒 → 50 B/s；发送 200 字节 / 2 秒 → 100 B/s
        assertEquals(50.0, num(nic.get("rx_bytes_per_second")).doubleValue());
        assertEquals(100.0, num(nic.get("tx_bytes_per_second")).doubleValue());
        assertEquals(1200L, num(nic.get("rx_bytes_total")).longValue());
        assertEquals(2400L, num(nic.get("tx_bytes_total")).longValue());
        assertFalse(result.containsKey("warnings"));
        assertNotNull(Instant.parse((String) result.get("checked_at")));
        assertTrue(session.walkLimits.contains(32), "分区/网卡遍历限制为 32 行");
    }

    @Test
    void loopbackInterfaceIsIgnored() {
        ReaderSession session = new ReaderSession();
        session.interfaces.put(1, "lo");
        Map<String, Object> result = new LinuxHostReader(1000, new FakeTime(2_000_000_000L))
                .inspect("192.0.2.20", 161, session, "test-only");
        List<?> interfaces = (List<?>) result.get("interfaces");
        assertEquals(1, interfaces.size());
        assertEquals("eth0", ((Map<?, ?>) interfaces.get(0)).get("name"));
    }

    @Test
    void storageFallsBackToHostResourcesMib() {
        FallbackSession session = new FallbackSession();
        Map<String, Object> result = new LinuxHostReader(1000, new FakeTime(2_000_000_000L))
                .inspect("192.0.2.20", 161, session, "test-only");
        assertTrue((Boolean) result.get("ok"));
        Map<?, ?> disk = (Map<?, ?>) ((List<?>) result.get("disks")).get(0);
        assertEquals("/", disk.get("path"));
        assertEquals(0.75, num(disk.get("available_gib")).doubleValue());
        assertEquals(25.0, num(disk.get("used_percent")).doubleValue());
        assertNull(disk.get("inode_used_percent"));
        assertEquals("hrStorage", disk.get("source"));
        String warnings = String.valueOf(result.get("warnings"));
        assertTrue(warnings.contains("inode 使用率不可用"));
        assertTrue(warnings.contains("HOST-RESOURCES-MIB"));
        assertTrue(session.walkLimits.contains(64), "hrStorage 描述遍历限制为 64 行");
    }

    @Test
    void missingOrDecreasingCountersProduceNullRates() {
        ReaderSession decreasing = new ReaderSession();
        decreasing.decreasing = true;
        Map<String, Object> result = new LinuxHostReader(1000, new FakeTime(2_000_000_000L))
                .inspect("192.0.2.20", 161, decreasing, "test-only");
        Map<?, ?> nic = (Map<?, ?>) ((List<?>) result.get("interfaces")).get(0);
        assertTrue(nic.containsKey("rx_bytes_per_second"));
        assertNull(nic.get("rx_bytes_per_second"));
        assertNull(nic.get("tx_bytes_per_second"));
        assertFalse(result.containsKey("warnings"), "计数器倒退不是缺失，不应产生额外警告");

        ReaderSession missing = new ReaderSession();
        missing.missingRxCounter = true;
        Map<String, Object> missingResult = new LinuxHostReader(1000, new FakeTime(2_000_000_000L))
                .inspect("192.0.2.20", 161, missing, "test-only");
        Map<?, ?> missingNic = (Map<?, ?>) ((List<?>) missingResult.get("interfaces")).get(0);
        assertNull(missingNic.get("rx_bytes_per_second"));
        assertNull(missingNic.get("rx_bytes_total"));
        assertTrue(String.valueOf(missingResult.get("warnings")).contains("部分网卡不支持 64 位流量计数器"));
    }

    @Test
    void partialSuccessKeepsAvailableValuesAndWarnings() {
        ReaderSession session = new ReaderSession();
        session.missingAvailable = true;
        Map<String, Object> result = new LinuxHostReader(1000, new FakeTime(2_000_000_000L))
                .inspect("192.0.2.20", 161, session, "test-only");
        assertTrue((Boolean) result.get("ok"));
        Map<?, ?> memory = (Map<?, ?>) result.get("memory");
        assertNull(memory.get("available_gib"));
        assertNull(memory.get("available_percent"));
        assertEquals(4.0, num(memory.get("total_gib")).doubleValue());
        assertTrue(String.valueOf(result.get("warnings")).contains("memSysAvail OID 不可用"));
    }

    @Test
    void timeoutAndNoMetricsAreExplicitFailures() {
        ReaderSession timeout = new ReaderSession();
        timeout.timeout = true;
        Map<String, Object> failed = new LinuxHostReader(1000, new FakeTime(2_000_000_000L))
                .inspect("192.0.2.20", 161, timeout, "test-only");
        assertFalse((Boolean) failed.get("ok"));
        assertEquals(false, ((Map<?, ?>) failed.get("connectivity")).get("snmp_reachable"));
        assertEquals("snmp_timeout", failed.get("error_code"));
        assertTrue(String.valueOf(failed.get("error")).contains("timed out"));
        assertNotNull(failed.get("checked_at"));

        ReaderSession noMetrics = new ReaderSession();
        noMetrics.noMetrics = true;
        Map<String, Object> empty = new LinuxHostReader(1000, new FakeTime(2_000_000_000L))
                .inspect("192.0.2.20", 161, noMetrics, "test-only");
        assertFalse((Boolean) empty.get("ok"));
        assertEquals("no_metrics", empty.get("error_code"));
        assertTrue(String.valueOf(empty.get("error")).contains("SNMP 已响应"));
    }
}