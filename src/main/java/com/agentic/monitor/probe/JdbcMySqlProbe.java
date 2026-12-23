package com.agentic.monitor.probe;

import com.agentic.monitor.inventory.AssetConfig;
import com.agentic.monitor.util.Sanitizer;
import com.agentic.monitor.util.Times;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * live 模式 MySQL 探针：固定只读查询（与旧项目 _mysql_check/_mysql_catalog 行为一致）。
 * 只读取实例状态、全局变量和 information_schema 元数据，不读取业务表内容，不接受自定义 SQL。
 */
public class JdbcMySqlProbe implements MySqlProbe {

    public static final List<String> STATUS = List.of(
            "Uptime", "Threads_connected", "Threads_running", "Questions", "Slow_queries",
            "Aborted_connects", "Connections", "Com_select", "Com_insert", "Com_update",
            "Com_delete", "Innodb_buffer_pool_reads", "Innodb_buffer_pool_read_requests",
            "Innodb_buffer_pool_bytes_data");
    public static final List<String> SYSTEM_SCHEMAS = List.of(
            "information_schema", "mysql", "performance_schema", "sys");
    public static final int MYSQL_DETAIL_LIMIT = 50;

    public static final String SQL_BASIC = "SELECT VERSION(), @@hostname, @@read_only";
    public static final String SQL_STATUS_PREFIX = "SHOW GLOBAL STATUS WHERE Variable_name IN ";
    public static final String SQL_MAX_CONNECTIONS = "SHOW GLOBAL VARIABLES LIKE 'max_connections'";
    public static final String SQL_SCHEMATA = "SELECT SCHEMA_NAME FROM information_schema.SCHEMATA "
            + "WHERE SCHEMA_NAME NOT IN (?,?,?,?) ORDER BY SCHEMA_NAME";
    public static final String SQL_TABLE_SUMMARY = "SELECT TABLE_SCHEMA, SUM(TABLE_TYPE = 'BASE TABLE'), "
            + "SUM(TABLE_TYPE = 'VIEW'), COALESCE(SUM(CASE WHEN TABLE_TYPE = 'BASE TABLE' THEN TABLE_ROWS ELSE 0 END), 0), "
            + "COALESCE(SUM(DATA_LENGTH), 0), COALESCE(SUM(INDEX_LENGTH), 0) "
            + "FROM information_schema.TABLES WHERE TABLE_SCHEMA NOT IN (?,?,?,?) GROUP BY TABLE_SCHEMA";
    public static final String SQL_TABLES = "SELECT TABLE_SCHEMA, TABLE_NAME, ENGINE, TABLE_ROWS, DATA_LENGTH, "
            + "INDEX_LENGTH FROM information_schema.TABLES WHERE TABLE_SCHEMA NOT IN (?,?,?,?) "
            + "AND TABLE_TYPE = 'BASE TABLE' ORDER BY TABLE_SCHEMA, TABLE_NAME LIMIT ?";
    public static final String SQL_VIEWS = "SELECT TABLE_SCHEMA, TABLE_NAME FROM information_schema.TABLES "
            + "WHERE TABLE_SCHEMA NOT IN (?,?,?,?) AND TABLE_TYPE = 'VIEW' "
            + "ORDER BY TABLE_SCHEMA, TABLE_NAME LIMIT ?";

    private final EnvProvider env;
    private final SqlSessionOpener opener;

    public JdbcMySqlProbe(EnvProvider env) {
        this(env, JdbcSqlSession.defaultOpener());
    }

    public JdbcMySqlProbe(EnvProvider env, SqlSessionOpener opener) {
        this.env = env;
        this.opener = opener;
    }

    @Override
    public Map<String, Object> probe(String asset, AssetConfig config) {
        LinkedHashMap<String, Object> base = new LinkedHashMap<>();
        base.put("asset", asset);
        base.put("kind", "mysql");
        base.put("host", config.host());
        base.put("checked_at", Times.nowIso());
        ServiceConnection connection;
        try {
            connection = ServiceConnection.resolve(asset, config, "mysql", env);
        } catch (ProbeConfigException ex) {
            base.put("ok", false);
            base.put("error_code", ex.getErrorCode());
            base.put("error", ex.getMessage());
            return base;
        }
        SqlSession session = null;
        try {
            session = opener.open(connection);
        } catch (Exception ex) {
            base.put("ok", false);
            base.put("error_code", classify(ex));
            base.put("error", "mysql check failed: " + safeType(ex));
            return base;
        }
        try {
            Map<String, Object> result = mysqlCheck(session, connection.host(), connection.port());
            base.putAll(result);
            base.put("ok", true);
            return base;
        } catch (RuntimeException ex) {
            base.put("ok", false);
            base.put("error_code", ex instanceof SqlQueryException sql && "HYT00".equals(sql.getSqlState())
                    ? "probe_timeout" : "query_failed");
            base.put("error", "mysql check failed: " + (ex instanceof SqlQueryException ? "query_error"
                    : Sanitizer.exceptionType(ex)));
            return base;
        } finally {
            session.close();
        }
    }

    private static String classify(Exception ex) {
        String type = Sanitizer.exceptionType(ex);
        String chain = causeTypes(ex);
        if (ex instanceof java.net.SocketTimeoutException || type.contains("Timeout") || chain.contains("Timeout")) {
            return "probe_timeout";
        }
        return "connection_failed";
    }

    private static String safeType(Exception ex) {
        String type = Sanitizer.exceptionType(ex);
        if (type.contains("Timeout") || ex instanceof java.net.SocketTimeoutException) {
            return "timeout";
        }
        return type;
    }

    private static String causeTypes(Throwable throwable) {
        StringBuilder builder = new StringBuilder();
        Throwable current = throwable.getCause();
        int depth = 0;
        while (current != null && depth++ < 8) {
            builder.append(current.getClass().getSimpleName()).append(' ');
            current = current.getCause();
        }
        return builder.toString();
    }

    /** 固定查询流程：版本/运行状态/最大连接数/InnoDB 指标 + 元数据目录（失败时保留基础状态）。 */
    Map<String, Object> mysqlCheck(SqlSession session, String host, int port) {
        List<SqlSession.Row> basicRows = session.query(SQL_BASIC, List.of());
        if (basicRows.isEmpty()) {
            throw new SqlQueryException("basic query returned no rows", null);
        }
        SqlSession.Row basic = basicRows.get(0);
        String version = asString(basic.get(0));
        String serverHost = asString(basic.get(1));
        boolean readOnly = asBoolean(basic.get(2));

        LinkedHashMap<String, Object> status = new LinkedHashMap<>();
        String placeholders = String.join(",", Collections.nCopies(STATUS.size(), "?"));
        List<Object> statusParams = new ArrayList<>(STATUS);
        for (SqlSession.Row row : session.query(SQL_STATUS_PREFIX + "(" + placeholders + ")", statusParams)) {
            String key = asString(row.get(0));
            Object raw = row.get(1);
            Long value = parseLong(raw);
            if (key != null && value != null) {
                status.put(key, value);
            }
        }

        Long maxConnections = null;
        List<SqlSession.Row> variableRows = session.query(SQL_MAX_CONNECTIONS, List.of());
        if (!variableRows.isEmpty()) {
            maxConnections = parseLong(variableRows.get(0).get(1));
        }

        Map<String, Object> catalog;
        try {
            catalog = catalog(session);
        } catch (RuntimeException ex) {
            catalog = new LinkedHashMap<>();
            catalog.put("metadata_error", safeMetadataError(ex));
        }

        Object bufferValue = status.remove("Innodb_buffer_pool_bytes_data");
        Long bufferBytes = bufferValue == null ? null : ((Number) bufferValue).longValue();
        Long threadsConnected = numberOf(status.get("Threads_connected"));
        Long reads = numberOf(status.get("Innodb_buffer_pool_reads"));
        Long requests = numberOf(status.get("Innodb_buffer_pool_read_requests"));

        Double connectionUsage = (maxConnections != null && maxConnections != 0 && threadsConnected != null)
                ? Times.round(threadsConnected * 100.0 / maxConnections, 2) : null;
        Double hitPercent = (reads != null && requests != null && requests != 0)
                ? Times.round((1 - reads / (double) requests) * 100.0, 2) : null;
        Double bufferGib = bufferBytes == null ? null
                : Times.round(bufferBytes / (1024d * 1024d * 1024d), 3);

        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("version", version);
        result.put("server_host", serverHost);
        result.put("endpoint", host + ":" + port);
        result.put("read_only", readOnly);
        result.putAll(catalog);
        result.put("status", status);
        result.put("max_connections", maxConnections);
        result.put("connection_usage_percent", connectionUsage);
        result.put("innodb_buffer_pool_data_gib", bufferGib);
        result.put("innodb_buffer_pool_hit_percent", hitPercent);
        return result;
    }

    /** 发现可见业务库并汇总表/视图（表与视图明细各最多 50 条，保留截断标识）。 */
    Map<String, Object> catalog(SqlSession session) {
        List<Object> systemArgs = new ArrayList<>(SYSTEM_SCHEMAS);
        List<String> names = new ArrayList<>();
        for (SqlSession.Row row : session.query(SQL_SCHEMATA, systemArgs)) {
            String name = asString(row.get(0));
            if (name != null) {
                names.add(name);
            }
        }

        Map<String, LinkedHashMap<String, Object>> summaries = new LinkedHashMap<>();
        for (SqlSession.Row row : session.query(SQL_TABLE_SUMMARY, new ArrayList<>(SYSTEM_SCHEMAS))) {
            String name = asString(row.get(0));
            long tableCount = toLong(row.get(1));
            long viewCount = toLong(row.get(2));
            long rows = toLong(row.get(3));
            long dataBytes = toLong(row.get(4));
            long indexBytes = toLong(row.get(5));
            LinkedHashMap<String, Object> summary = new LinkedHashMap<>();
            summary.put("name", name);
            summary.put("table_count", tableCount);
            summary.put("view_count", viewCount);
            summary.put("estimated_rows", rows);
            summary.put("data_gib", sizeGib(dataBytes));
            summary.put("index_gib", sizeGib(indexBytes));
            summary.put("total_gib", sizeGib(dataBytes + indexBytes));
            if (name != null) {
                summaries.put(name, summary);
            }
        }
        List<Map<String, Object>> databases = new ArrayList<>();
        for (String name : names) {
            LinkedHashMap<String, Object> summary = summaries.get(name);
            if (summary != null) {
                databases.add(summary);
            } else {
                LinkedHashMap<String, Object> empty = new LinkedHashMap<>();
                empty.put("name", name);
                empty.put("table_count", 0L);
                empty.put("view_count", 0L);
                empty.put("estimated_rows", 0L);
                empty.put("data_gib", 0.0);
                empty.put("index_gib", 0.0);
                empty.put("total_gib", 0.0);
                databases.add(empty);
            }
        }

        List<Object> tableArgs = new ArrayList<>(SYSTEM_SCHEMAS);
        tableArgs.add((long) MYSQL_DETAIL_LIMIT + 1);
        List<SqlSession.Row> tableRows = session.query(SQL_TABLES, tableArgs);
        List<Map<String, Object>> tables = new ArrayList<>();
        for (int index = 0; index < Math.min(tableRows.size(), MYSQL_DETAIL_LIMIT); index++) {
            SqlSession.Row row = tableRows.get(index);
            String database = asString(row.get(0));
            String name = asString(row.get(1));
            String engine = asString(row.get(2));
            Object rowsRaw = row.get(3);
            Long estimatedRows = rowsRaw == null ? null : parseLong(rowsRaw);
            long dataBytes = toLong(row.get(4));
            long indexBytes = toLong(row.get(5));
            LinkedHashMap<String, Object> table = new LinkedHashMap<>();
            table.put("database", database);
            table.put("name", name);
            table.put("engine", engine);
            table.put("estimated_rows", estimatedRows);
            table.put("data_gib", sizeGib(dataBytes));
            table.put("index_gib", sizeGib(indexBytes));
            table.put("total_gib", sizeGib(dataBytes + indexBytes));
            tables.add(table);
        }

        List<Object> viewArgs = new ArrayList<>(SYSTEM_SCHEMAS);
        viewArgs.add((long) MYSQL_DETAIL_LIMIT + 1);
        List<SqlSession.Row> viewRows = session.query(SQL_VIEWS, viewArgs);
        List<Map<String, Object>> views = new ArrayList<>();
        for (int index = 0; index < Math.min(viewRows.size(), MYSQL_DETAIL_LIMIT); index++) {
            SqlSession.Row row = viewRows.get(index);
            LinkedHashMap<String, Object> view = new LinkedHashMap<>();
            view.put("database", asString(row.get(0)));
            view.put("name", asString(row.get(1)));
            views.add(view);
        }

        long totalTables = 0;
        long totalViews = 0;
        for (Map<String, Object> database : databases) {
            totalTables += toLong(database.get("table_count"));
            totalViews += toLong(database.get("view_count"));
        }
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("database_count", databases.size());
        result.put("table_count", totalTables);
        result.put("view_count", totalViews);
        result.put("databases", databases);
        result.put("tables", tables);
        result.put("tables_truncated", tableRows.size() > MYSQL_DETAIL_LIMIT);
        result.put("views", views);
        result.put("views_truncated", viewRows.size() > MYSQL_DETAIL_LIMIT);
        return result;
    }

    static double sizeGib(long bytes) {
        return Times.round(bytes / 1073741824d, 6);
    }

    private static String safeMetadataError(RuntimeException ex) {
        if (ex instanceof SqlQueryException sql) {
            if ("HYT00".equals(sql.getSqlState())) {
                return "timeout";
            }
            if (sql.getSqlState() != null && sql.getSqlState().startsWith("42")) {
                return "access_denied";
            }
        }
        return "metadata_unavailable";
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static boolean asBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            return number.intValue() != 0;
        }
        if (value == null) {
            return false;
        }
        String text = String.valueOf(value).trim();
        return "1".equals(text) || "true".equalsIgnoreCase(text) || "on".equalsIgnoreCase(text);
    }

    private static Long parseLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static long toLong(Object value) {
        Long parsed = parseLong(value);
        return parsed == null ? 0L : parsed;
    }

    private static Long numberOf(Object value) {
        return value instanceof Number number ? number.longValue() : parseLong(value);
    }
}