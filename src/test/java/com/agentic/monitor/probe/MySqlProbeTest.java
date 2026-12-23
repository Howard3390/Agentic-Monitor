package com.agentic.monitor.probe;

import com.agentic.monitor.inventory.AssetConfig;
import com.agentic.monitor.inventory.ServiceSettings;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MySqlProbeTest {

    private static SqlSession.Row row(Object... values) {
        return new JdbcSqlSession.ArrayRow(values);
    }

    static class FakeSqlSession implements SqlSession {
        List<Row> basic = List.of(row("5.7.44", "example-mysql", 0));
        List<Row> status = List.of();
        List<Row> maxConnections = List.of(row("max_connections", "151"));
        List<Row> schemas = List.of();
        List<Row> summaries = List.of();
        List<Row> tables = List.of();
        List<Row> views = List.of();
        RuntimeException summaryError;
        RuntimeException basicError;
        final List<String> sqls = new ArrayList<>();
        final List<List<Object>> params = new ArrayList<>();
        boolean closed = false;

        @Override
        public List<Row> query(String sql, List<Object> queryParams) {
            sqls.add(sql);
            params.add(queryParams == null ? List.of() : queryParams);
            if (sql.equals(JdbcMySqlProbe.SQL_BASIC)) {
                if (basicError != null) {
                    throw basicError;
                }
                return basic;
            }
            if (sql.startsWith(JdbcMySqlProbe.SQL_STATUS_PREFIX)) {
                return status;
            }
            if (sql.equals(JdbcMySqlProbe.SQL_MAX_CONNECTIONS)) {
                return maxConnections;
            }
            if (sql.equals(JdbcMySqlProbe.SQL_SCHEMATA)) {
                return schemas;
            }
            if (sql.equals(JdbcMySqlProbe.SQL_TABLE_SUMMARY)) {
                if (summaryError != null) {
                    throw summaryError;
                }
                return summaries;
            }
            if (sql.equals(JdbcMySqlProbe.SQL_TABLES)) {
                return tables;
            }
            if (sql.equals(JdbcMySqlProbe.SQL_VIEWS)) {
                return views;
            }
            throw new IllegalStateException("unexpected sql: " + sql);
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private static AssetConfig asset(String host, String service) {
        Map<String, ServiceSettings> services = new LinkedHashMap<>();
        if (service != null) {
            services.put(service, new ServiceSettings("TEST_HOST", "TEST_PORT", "TEST_USER", "TEST_PASSWORD"));
        }
        return new AssetConfig("host", "snmp_v2c", "linux_host", "Linux 主机", "", host, 161, "COMM", Map.of(), services);
    }

    private static Map<String, String> env() {
        Map<String, String> env = new HashMap<>();
        env.put("TEST_HOST", "192.0.2.10");
        env.put("TEST_PORT", "3308");
        env.put("TEST_USER", "monitor");
        env.put("TEST_PASSWORD", "s3cret-value");
        return env;
    }

    @Test
    void mysqlCheckReturnsCuratedValuesWithoutCredentials() throws Exception {
        Map<String, String> env = env();
        FakeSqlSession session = new FakeSqlSession();
        session.status = List.of(
                row("Uptime", "123"), row("Threads_connected", "3"),
                row("Innodb_buffer_pool_reads", "1"), row("Innodb_buffer_pool_read_requests", "100"));
        session.schemas = List.of(row("example_logs"), row("example_store"));
        session.summaries = List.of(
                row("example_logs", 1L, 0L, 3L, 16384L, 16384L),
                row("example_store", 2L, 1L, 7L, 32768L, 16384L));
        session.tables = List.of(
                row("example_logs", "events", "InnoDB", 3L, 16384L, 16384L),
                row("example_store", "customers", "InnoDB", 3L, 16384L, 0L),
                row("example_store", "orders", "InnoDB", 4L, 16384L, 16384L));
        session.views = List.of(row("example_store", "order_summary"));

        AtomicBoolean opened = new AtomicBoolean(false);
        JdbcMySqlProbe probe = new JdbcMySqlProbe(env::get, connection -> {
            opened.set(true);
            return session;
        });
        Map<String, Object> result = probe.probe("host", asset("192.0.2.10", "mysql"));

        assertTrue(opened.get());
        assertTrue((Boolean) result.get("ok"));
        assertEquals("mysql", result.get("kind"));
        assertEquals("192.0.2.10:3308", result.get("endpoint"));
        assertEquals("5.7.44", result.get("version"));
        assertEquals("example-mysql", result.get("server_host"));
        assertEquals(false, result.get("read_only"));
        assertEquals(2, result.get("database_count"));
        assertEquals(3L, ((Number) result.get("table_count")).longValue());
        assertEquals(1L, ((Number) result.get("view_count")).longValue());
        assertEquals("example_store", ((Map<?, ?>) ((List<?>) result.get("databases")).get(1)).get("name"));
        Map<?, ?> orders = (Map<?, ?>) ((List<?>) result.get("tables")).get(2);
        assertEquals("orders", orders.get("name"));
        assertEquals(4L, ((Number) orders.get("estimated_rows")).longValue());
        assertTrue(((Number) orders.get("total_gib")).doubleValue() > 0.0);
        assertEquals("order_summary", ((Map<?, ?>) ((List<?>) result.get("views")).get(0)).get("name"));
        assertEquals(false, result.get("tables_truncated"));
        assertEquals(false, result.get("views_truncated"));

        Map<?, ?> status = (Map<?, ?>) result.get("status");
        assertEquals(123L, ((Number) status.get("Uptime")).longValue());
        assertFalse(status.containsKey("Innodb_buffer_pool_bytes_data"));
        assertEquals(151L, ((Number) result.get("max_connections")).longValue());
        assertEquals(1.99, ((Number) result.get("connection_usage_percent")).doubleValue());
        assertEquals(99.0, ((Number) result.get("innodb_buffer_pool_hit_percent")).doubleValue());
        assertNull(result.get("innodb_buffer_pool_data_gib"));

        String json = new ObjectMapper().writeValueAsString(result);
        assertFalse(json.contains("s3cret-value"));
        assertFalse(json.contains("monitor"));
        assertTrue(session.closed);

        // 固定查询顺序与参数
        assertEquals(List.of(
                JdbcMySqlProbe.SQL_BASIC,
                JdbcMySqlProbe.SQL_STATUS_PREFIX + "(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                JdbcMySqlProbe.SQL_MAX_CONNECTIONS,
                JdbcMySqlProbe.SQL_SCHEMATA,
                JdbcMySqlProbe.SQL_TABLE_SUMMARY,
                JdbcMySqlProbe.SQL_TABLES,
                JdbcMySqlProbe.SQL_VIEWS), session.sqls);
        assertEquals(JdbcMySqlProbe.STATUS, session.params.get(1));
        assertEquals(JdbcMySqlProbe.SYSTEM_SCHEMAS, session.params.get(3));
        assertEquals(List.of("information_schema", "mysql", "performance_schema", "sys", 51L), session.params.get(5));
        assertEquals(List.of("information_schema", "mysql", "performance_schema", "sys", 51L), session.params.get(6));
    }

    @Test
    void tableDetailsAreBoundedWithoutLosingTotalCount() {
        FakeSqlSession session = new FakeSqlSession();
        session.schemas = List.of(row("shop"));
        session.summaries = List.of(row("shop", 51L, 0L, 51L, 51L * 16384L, 0L));
        List<SqlSession.Row> tables = new ArrayList<>();
        for (int index = 0; index < 51; index++) {
            tables.add(row("shop", "table_" + index, "InnoDB", 1L, 16384L, 0L));
        }
        session.tables = tables;
        JdbcMySqlProbe probe = new JdbcMySqlProbe(env()::get, connection -> session);
        Map<String, Object> catalog = probe.catalog(session);
        assertEquals(51L, ((Number) catalog.get("table_count")).longValue());
        assertEquals(50, ((List<?>) catalog.get("tables")).size());
        assertEquals(true, catalog.get("tables_truncated"));
        assertEquals(false, catalog.get("views_truncated"));
        assertEquals(51L, session.params.get(2).get(4));
    }

    @Test
    void metadataFailureKeepsBasicStatus() {
        FakeSqlSession session = new FakeSqlSession();
        session.status = List.of(row("Uptime", "456"));
        session.schemas = List.of(row("example_store"));
        session.summaryError = new SqlQueryException("query failed", "42000");
        JdbcMySqlProbe probe = new JdbcMySqlProbe(env()::get, connection -> session);
        Map<String, Object> result = probe.probe("host", asset("192.0.2.10", "mysql"));
        assertTrue((Boolean) result.get("ok"));
        assertEquals("access_denied", result.get("metadata_error"));
        assertFalse(result.containsKey("database_count"));
        assertEquals(456L, ((Number) ((Map<?, ?>) result.get("status")).get("Uptime")).longValue());
        assertEquals("5.7.44", result.get("version"));
        assertTrue(session.closed);
    }

    @Test
    void zeroOrMissingMetricsProduceNullRates() {
        FakeSqlSession session = new FakeSqlSession();
        session.basic = List.of(row("8.0.36", "example-mysql", 1));
        session.maxConnections = List.of();
        session.status = List.of(row("Uptime", "10"), row("Threads_connected", "3"),
                row("Innodb_buffer_pool_read_requests", "0"), row("Innodb_buffer_pool_bytes_data", "1073741824"));
        JdbcMySqlProbe probe = new JdbcMySqlProbe(env()::get, connection -> session);
        Map<String, Object> result = probe.probe("host", asset("192.0.2.10", "mysql"));
        assertTrue((Boolean) result.get("ok"));
        assertEquals(true, result.get("read_only"));
        assertNull(result.get("connection_usage_percent"));
        assertNull(result.get("innodb_buffer_pool_hit_percent"));
        assertEquals(1.0, ((Number) result.get("innodb_buffer_pool_data_gib")).doubleValue());

        FakeSqlSession second = new FakeSqlSession();
        second.maxConnections = List.of(row("max_connections", "151"));
        second.status = List.of(row("Innodb_buffer_pool_read_requests", "100"));
        JdbcMySqlProbe secondProbe = new JdbcMySqlProbe(env()::get, connection -> second);
        Map<String, Object> secondResult = secondProbe.probe("host", asset("192.0.2.10", "mysql"));
        assertTrue((Boolean) secondResult.get("ok"));
        assertNull(secondResult.get("connection_usage_percent"), "缺少 Threads_connected 时为 null");
        assertNull(secondResult.get("innodb_buffer_pool_hit_percent"), "缺少 reads 指标时为 null");
    }

    @Test
    void invalidConfigurationIsRejectedBeforeOpeningSession() {
        Map<String, String> env = env();
        env.put("TEST_HOST", "192.0.2.11");
        AtomicBoolean opened = new AtomicBoolean(false);
        JdbcMySqlProbe probe = new JdbcMySqlProbe(env::get, connection -> {
            opened.set(true);
            return new FakeSqlSession();
        });
        Map<String, Object> mismatch = probe.probe("host", asset("192.0.2.10", "mysql"));
        assertFalse((Boolean) mismatch.get("ok"));
        assertEquals("host_mismatch", mismatch.get("error_code"));
        assertFalse(opened.get());
        assertFalse(String.valueOf(mismatch).contains("s3cret-value"));

        Map<String, String> missingEnv = new HashMap<>();
        missingEnv.put("TEST_HOST", "192.0.2.10");
        JdbcMySqlProbe missingProbe = new JdbcMySqlProbe(missingEnv::get, connection -> {
            opened.set(true);
            return new FakeSqlSession();
        });
        Map<String, Object> missing = missingProbe.probe("host", asset("192.0.2.10", "mysql"));
        assertFalse((Boolean) missing.get("ok"));
        assertEquals("missing_env", missing.get("error_code"));
        assertTrue(String.valueOf(missing.get("error")).contains("TEST_PASSWORD"));
        assertFalse(opened.get());

        JdbcMySqlProbe unconfigured = new JdbcMySqlProbe(env()::get, connection -> new FakeSqlSession());
        Map<String, Object> noService = unconfigured.probe("host", asset("192.0.2.10", null));
        assertFalse((Boolean) noService.get("ok"));
        assertEquals("service_not_configured", noService.get("error_code"));
    }

    @Test
    void driverExceptionsAreMappedToSafeErrors() {
        JdbcMySqlProbe connectFailure = new JdbcMySqlProbe(env()::get, connection -> {
            throw new RuntimeException("connect failed s3cret-value 192.0.2.10");
        });
        Map<String, Object> failed = connectFailure.probe("host", asset("192.0.2.10", "mysql"));
        assertFalse((Boolean) failed.get("ok"));
        assertEquals("connection_failed", failed.get("error_code"));
        assertEquals("mysql check failed: RuntimeException", failed.get("error"));
        assertFalse(String.valueOf(failed).contains("s3cret-value"));

        FakeSqlSession session = new FakeSqlSession();
        session.basicError = new SqlQueryException("query failed", null);
        JdbcMySqlProbe queryFailure = new JdbcMySqlProbe(env()::get, connection -> session);
        Map<String, Object> queryFailed = queryFailure.probe("host", asset("192.0.2.10", "mysql"));
        assertFalse((Boolean) queryFailed.get("ok"));
        assertEquals("query_failed", queryFailed.get("error_code"));
        assertTrue(session.closed);
        assertNotNull(queryFailed.get("checked_at"));
    }
}