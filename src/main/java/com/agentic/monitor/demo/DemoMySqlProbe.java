package com.agentic.monitor.demo;

import com.agentic.monitor.config.AppProperties;
import com.agentic.monitor.inventory.AssetConfig;
import com.agentic.monitor.probe.MySqlProbe;
import com.agentic.monitor.util.Times;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * demo MySQL 探针：example-linux 连接占用率较高（142/151 ≈ 94.04%），
 * example-slow 慢速成功。数值由与真实探针相同的公式计算。
 */
public class DemoMySqlProbe implements MySqlProbe {

    private final AppProperties.Demo demo;

    public DemoMySqlProbe(AppProperties.Demo demo) {
        this.demo = demo;
    }

    @Override
    public Map<String, Object> probe(String asset, AssetConfig config) {
        boolean slow = DemoFixtures.ASSET_SLOW.equals(asset);
        DemoSnmpProbe.sleep(slow ? demo.getSlowProbeDelayMs() : demo.getProbeDelayMs());
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("asset", asset);
        result.put("kind", "mysql");
        result.put("host", config.host());
        result.put("checked_at", Times.nowIso());
        if (slow) {
            result.putAll(slowFixture(config.host()));
        } else {
            result.putAll(linuxFixture(config.host()));
        }
        result.put("ok", true);
        return result;
    }

    private static Map<String, Object> linuxFixture(String host) {
        LinkedHashMap<String, Object> status = new LinkedHashMap<>();
        status.put("Uptime", 345_600L);
        status.put("Threads_connected", 142L);
        status.put("Threads_running", 5L);
        status.put("Questions", 1_250_000L);
        status.put("Slow_queries", 37L);
        status.put("Aborted_connects", 4L);
        status.put("Connections", 8_900L);
        status.put("Com_select", 980_000L);
        status.put("Com_insert", 12_000L);
        status.put("Com_update", 9_000L);
        status.put("Com_delete", 3_000L);
        status.put("Innodb_buffer_pool_reads", 1_500L);
        status.put("Innodb_buffer_pool_read_requests", 15_000_000L);

        List<TableFixture> tables = List.of(
                new TableFixture("example_logs", "events", "InnoDB", 125_000L, 12_582_912L, 0L),
                new TableFixture("example_store", "customers", "InnoDB", 3_200L, 1_048_576L, 16_384L),
                new TableFixture("example_store", "orders", "InnoDB", 48_000L, 8_388_608L,2_097_152L),
                new TableFixture("example_store", "products", "InnoDB", 1_200L, 524_288L, 65_536L));
        List<String[]> views = List.<String[]>of(new String[]{"example_store", "order_summary"});

        LinkedHashMap<String, Object> catalog = catalog(
                List.of("example_logs", "example_store"), tables, views);
        return compose(host, "8.0.36", "example-mysql", false, catalog, status, 151L,
                536_870_912L, status.get("Innodb_buffer_pool_reads"),
                status.get("Innodb_buffer_pool_read_requests"));
    }

    private static Map<String, Object> slowFixture(String host) {
        LinkedHashMap<String, Object> status = new LinkedHashMap<>();
        status.put("Uptime", 7_200L);
        status.put("Threads_connected", 8L);
        status.put("Threads_running", 2L);
        status.put("Questions", 52_000L);
        status.put("Slow_queries", 0L);
        status.put("Aborted_connects", 0L);
        status.put("Connections", 300L);
        status.put("Com_select", 40_000L);
        status.put("Com_insert", 1_200L);
        status.put("Com_update", 800L);
        status.put("Com_delete", 100L);
        status.put("Innodb_buffer_pool_reads", 1_000L);
        status.put("Innodb_buffer_pool_read_requests", 5_000_000L);

        List<TableFixture> tables = List.of(
                new TableFixture("example_app", "tasks", "InnoDB", 1_200L, 262_144L, 32_768L));
        LinkedHashMap<String, Object> catalog = catalog(List.of("example_app"), tables, List.of());
        return compose(host, "8.0.36", "example-slow-mysql", true, catalog, status, 151L,
                268_435_456L, status.get("Innodb_buffer_pool_reads"),
                status.get("Innodb_buffer_pool_read_requests"));
    }

    private record TableFixture(String database, String name, String engine, long rows,
                                long dataBytes, long indexBytes) {
    }

    private static Map<String, Object> compose(String host, String version, String serverHost, boolean readOnly,
                                               Map<String, Object> catalog, Map<String, Object> status,
                                               Long maxConnections, Long bufferBytes, Object readsRaw, Object requestsRaw) {
        Long reads = readsRaw instanceof Number number ? number.longValue() : null;
        Long requests = requestsRaw instanceof Number number ? number.longValue() : null;
        Long connected = status.get("Threads_connected") instanceof Number number ? number.longValue() : null;
        Double usage = (maxConnections != null && maxConnections != 0 && connected != null)
                ? Times.round(connected * 100.0 / maxConnections, 2) : null;
        Double hit = (reads != null && requests != null && requests != 0)
                ? Times.round((1 - reads / (double) requests) * 100.0, 2) : null;
        Double bufferGib = bufferBytes == null ? null
                : Times.round(bufferBytes / (1024d * 1024d * 1024d), 3);

        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("version", version);
        result.put("server_host", serverHost);
        result.put("endpoint", host + ":3306");
        result.put("read_only", readOnly);
        result.putAll(catalog);
        result.put("status", status);
        result.put("max_connections", maxConnections);
        result.put("connection_usage_percent", usage);
        result.put("innodb_buffer_pool_data_gib", bufferGib);
        result.put("innodb_buffer_pool_hit_percent", hit);
        return result;
    }

    private static LinkedHashMap<String, Object> catalog(List<String> databaseNames, List<TableFixture> tableFixtures,
                                                         List<String[]> viewFixtures) {
        LinkedHashMap<String, LinkedHashMap<String, Object>> summaries = new LinkedHashMap<>();
        for (String name : databaseNames) {
            LinkedHashMap<String, Object> summary = new LinkedHashMap<>();
            summary.put("name", name);
            summary.put("table_count", 0L);
            summary.put("view_count", 0L);
            summary.put("estimated_rows", 0L);
            summary.put("data_gib", 0.0);
            summary.put("index_gib", 0.0);
            summary.put("total_gib", 0.0);
            summaries.put(name, summary);
        }
        List<Object> tables = new ArrayList<>();
        long[] dataSums = new long[databaseNames.size()];
        long[] indexSums = new long[databaseNames.size()];
        long[] rowSums = new long[databaseNames.size()];
        long[] tableCounts = new long[databaseNames.size()];
        for (TableFixture table : tableFixtures) {
            int dbIndex = databaseNames.indexOf(table.database());
            if (dbIndex >= 0) {
                dataSums[dbIndex] += table.dataBytes();
                indexSums[dbIndex] += table.indexBytes();
                rowSums[dbIndex] += table.rows();
                tableCounts[dbIndex]++;
            }
            LinkedHashMap<String, Object> item = new LinkedHashMap<>();
            item.put("database", table.database());
            item.put("name", table.name());
            item.put("engine", table.engine());
            item.put("estimated_rows", table.rows());
            item.put("data_gib", sizeGib(table.dataBytes()));
            item.put("index_gib", sizeGib(table.indexBytes()));
            item.put("total_gib", sizeGib(table.dataBytes() + table.indexBytes()));
            tables.add(item);
        }
        long[] viewCounts = new long[databaseNames.size()];
        List<Object> views = new ArrayList<>();
        for (String[] view : viewFixtures) {
            int dbIndex = databaseNames.indexOf(view[0]);
            if (dbIndex >= 0) {
                viewCounts[dbIndex]++;
            }
            LinkedHashMap<String, Object> item = new LinkedHashMap<>();
            item.put("database", view[0]);
            item.put("name", view[1]);
            views.add(item);
        }
        List<Map<String, Object>> databases = new ArrayList<>();
        long totalTables = 0;
        long totalViews = 0;
        for (int index = 0; index < databaseNames.size(); index++) {
            LinkedHashMap<String, Object> summary = summaries.get(databaseNames.get(index));
            summary.put("table_count", tableCounts[index]);
            summary.put("view_count", viewCounts[index]);
            summary.put("estimated_rows", rowSums[index]);
            summary.put("data_gib", sizeGib(dataSums[index]));
            summary.put("index_gib", sizeGib(indexSums[index]));
            summary.put("total_gib", sizeGib(dataSums[index] + indexSums[index]));
            totalTables += tableCounts[index];
            totalViews += viewCounts[index];
            databases.add(summary);
        }
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("database_count", databases.size());
        result.put("table_count", totalTables);
        result.put("view_count", totalViews);
        result.put("databases", databases);
        result.put("tables", tables);
        result.put("tables_truncated", false);
        result.put("views", views);
        result.put("views_truncated", false);
        return result;
    }

    private static double sizeGib(long bytes) {
        return Times.round(bytes / 1073741824d, 6);
    }
}