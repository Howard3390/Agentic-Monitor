package com.agentic.monitor.probe;

import com.agentic.monitor.inventory.AssetConfig;
import com.agentic.monitor.inventory.ServiceSettings;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnmpProbeTest {

    private static AssetConfig asset(String profile, Map<String, String> checks) {
        return new AssetConfig("example-linux", "snmp_v2c", profile, "Linux 主机", "", "192.0.2.20", 161,
                "LINUX_SNMP_COMMUNITY", checks, Map.of());
    }

    @Test
    void missingCommunityIsExplicitErrorWithoutOpeningSession() {
        AtomicInteger opened = new AtomicInteger();
        Snmp4jProbe probe = new Snmp4jProbe(name -> null, new LinuxHostReader(10, new LinuxHostReader.TimeSource() {
            @Override
            public long nanoTime() {
                return 0;
            }

            @Override
            public void sleep(long millis) {
            }
        }), (host, port, community) -> {
            opened.incrementAndGet();
            throw new AssertionError("should not open session");
        });
        Map<String, Object> result = probe.probe("example-linux", asset("linux_host", Map.of()));
        assertFalse((Boolean) result.get("ok"));
        assertEquals("missing_env", result.get("error_code"));
        assertTrue(String.valueOf(result.get("error")).contains("LINUX_SNMP_COMMUNITY"));
        assertFalse(String.valueOf(result.get("error")).contains("value"));
        assertEquals(0, opened.get());
        assertEquals("snmp_v2c", result.get("kind"));
        assertNotNull(result.get("checked_at"));
    }

    @Test
    void linuxHostProfileUsesFixedReaderAndConfiguredCommunity() {
        List<String> captured = new ArrayList<>();
        LinuxHostReaderTest.ReaderSession session = new LinuxHostReaderTest.ReaderSession();
        Snmp4jProbe probe = new Snmp4jProbe(name -> name.equals("LINUX_SNMP_COMMUNITY") ? "secret-community" : null,
                new LinuxHostReader(1000, new LinuxHostReader.TimeSource() {
                    long nanos;

                    @Override
                    public long nanoTime() {
                        return nanos;
                    }

                    @Override
                    public void sleep(long millis) {
                        nanos += 2_000_000_000L;
                    }
                }),
                (host, port, community) -> {
                    captured.add(host + ":" + port + ":" + community);
                    return session;
                });
        Map<String, Object> result = probe.probe("example-linux", asset("linux_host", Map.of()));
        assertEquals(List.of("192.0.2.20:161:secret-community"), captured);
        assertTrue((Boolean) result.get("ok"));
        assertEquals("example-linux", result.get("asset"));
        assertEquals("snmp_v2c", result.get("kind"));
        Map<?, ?> cpu = (Map<?, ?>) result.get("cpu");
        assertEquals(1L, ((Number) cpu.get("utilization_percent")).longValue());
        Map<?, ?> memory = (Map<?, ?>) result.get("memory");
        assertEquals(4.0, ((Number) memory.get("total_gib")).doubleValue());
        Map<?, ?> disk = (Map<?, ?>) ((List<?>) result.get("disks")).get(0);
        assertFalse(disk.containsKey("available_kb"));
        assertNotNull(result.get("checked_at"));
    }

    @Test
    void plainModeQueriesOnlyConfiguredOids() {
        List<String> requested = new ArrayList<>();
        SnmpSession session = new TestSession() {
            @Override
            public Map<String, String> get(List<String> oids) {
                requested.addAll(oids);
                Map<String, String> out = new LinkedHashMap<>();
                out.put("1.3.6.1.2.1.1.5.0", "example-host");
                out.put("1.3.6.1.2.1.1.3.0", "12345");
                return out;
            }
        };
        Map<String, String> checks = new LinkedHashMap<>();
        checks.put("sysName", "1.3.6.1.2.1.1.5.0");
        checks.put("sysUpTime", "1.3.6.1.2.1.1.3.0");
        Snmp4jProbe probe = new Snmp4jProbe(name -> "community", new LinuxHostReader(), (h, p, c) -> session);
        Map<String, Object> result = probe.probe("example-linux", asset(null, checks));
        assertEquals(List.of("1.3.6.1.2.1.1.5.0", "1.3.6.1.2.1.1.3.0"), requested);
        assertTrue((Boolean) result.get("ok"));
        assertNull(result.get("error_code"));
        Map<?, ?> values = (Map<?, ?>) result.get("values");
        Map<?, ?> sysName = (Map<?, ?>) values.get("sysName");
        assertEquals("1.3.6.1.2.1.1.5.0", sysName.get("oid"));
        assertEquals("example-host", sysName.get("value"));
        assertEquals("12345", ((Map<?, ?>) values.get("sysUpTime")).get("value"));
    }

    @Test
    void unsupportedOidsAreReportedAsPartialFailure() {
        SnmpSession session = new TestSession() {
            @Override
            public Map<String, String> get(List<String> oids) {
                Map<String, String> out = new LinkedHashMap<>();
                out.put("1.3.6.1.2.1.1.5.0", "example-host");
                out.put("1.3.6.1.2.1.1.3.0", null);
                return out;
            }
        };
        Map<String, String> checks = new LinkedHashMap<>();
        checks.put("sysName", "1.3.6.1.2.1.1.5.0");
        checks.put("sysUpTime", "1.3.6.1.2.1.1.3.0");
        Snmp4jProbe probe = new Snmp4jProbe(name -> "community", new LinuxHostReader(), (h, p, c) -> session);
        Map<String, Object> result = probe.probe("example-linux", asset(null, checks));
        assertFalse((Boolean) result.get("ok"));
        assertEquals("unsupported_oids", result.get("error_code"));
        assertEquals("Unsupported OIDs: sysUpTime", result.get("error"));
        Map<?, ?> values = (Map<?, ?>) result.get("values");
        assertEquals(2, values.size());
        assertNull(((Map<?, ?>) values.get("sysUpTime")).get("value"));
    }

    @Test
    void timeoutFailureRedactsCommunity() {
        SnmpSession session = new TestSession() {
            @Override
            public Map<String, String> get(List<String> oids) {
                throw new SnmpException("snmp_timeout", "SNMP request timed out for secret-community");
            }
        };
        Map<String, String> checks = new LinkedHashMap<>();
        checks.put("sysName", "1.3.6.1.2.1.1.5.0");
        Snmp4jProbe probe = new Snmp4jProbe(name -> "secret-community", new LinuxHostReader(), (h, p, c) -> session);
        Map<String, Object> result = probe.probe("example-linux", asset(null, checks));
        assertFalse((Boolean) result.get("ok"));
        assertEquals("snmp_timeout", result.get("error_code"));
        assertTrue(String.valueOf(result.get("error")).contains("[redacted]"));
        assertFalse(String.valueOf(result).contains("secret-community"));
    }

    static class TestSession implements SnmpSession {
        @Override
        public Map<String, String> get(List<String> oids) {
            return Map.of();
        }

        @Override
        public Map<Integer, String> walk(String prefix, int limit) {
            return Map.of();
        }

        @Override
        public void close() {
        }
    }

    @SuppressWarnings("unused")
    private static ServiceSettings unused() {
        return null;
    }
}