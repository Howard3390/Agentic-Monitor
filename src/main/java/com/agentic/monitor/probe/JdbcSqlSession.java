package com.agentic.monitor.probe;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * JDBC 只读会话：连接超时 6 秒、读写超时 8 秒；关闭时释放连接。
 * 所有 SQL 都来自 MySqlProbe 内的固定常量，禁止传入自定义 SQL。
 */
public final class JdbcSqlSession implements SqlSession {

    public static final int CONNECT_TIMEOUT_SECONDS = 6;
    public static final int SOCKET_TIMEOUT_SECONDS = 8;

    private final Connection connection;

    private JdbcSqlSession(Connection connection) {
        this.connection = connection;
    }

    /** 默认 opener：直连 MySQL，自动提交只读查询，不加载本地文件、不允许批量多语句。 */
    public static SqlSessionOpener defaultOpener() {
        return connection -> {
            String url = "jdbc:mysql://" + connection.host() + ":" + connection.port()
                    + "/?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&useUnicode=true"
                    + "&connectionTimeZone=UTC&connectTimeout=" + CONNECT_TIMEOUT_SECONDS * 1000
                    + "&socketTimeout=" + SOCKET_TIMEOUT_SECONDS * 1000
                    + "&allowLoadLocalInfile=false&allowUrlInLocalInfile=false&allowMultiQueries=false";
            Properties properties = new Properties();
            properties.setProperty("user", connection.user());
            properties.setProperty("password", connection.password());
            properties.setProperty("connectTimeout", String.valueOf(CONNECT_TIMEOUT_SECONDS * 1000));
            properties.setProperty("socketTimeout", String.valueOf(SOCKET_TIMEOUT_SECONDS * 1000));
            Connection jdbc = DriverManager.getConnection(url, properties);
            try {
                jdbc.setReadOnly(true);
            } catch (SQLException ignored) {
                // 只读提示为最佳努力；账号权限仍由数据库控制
            }
            return new JdbcSqlSession(jdbc);
        };
    }

    @Override
    public List<Row> query(String sql, List<Object> params) {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setQueryTimeout(SOCKET_TIMEOUT_SECONDS);
            if (params != null) {
                for (int index = 0; index < params.size(); index++) {
                    statement.setObject(index + 1, params.get(index));
                }
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                int columns = resultSet.getMetaData().getColumnCount();
                List<Row> rows = new ArrayList<>();
                while (resultSet.next()) {
                    Object[] values = new Object[columns];
                    for (int column = 0; column < columns; column++) {
                        values[column] = resultSet.getObject(column + 1);
                    }
                    rows.add(new ArrayRow(values));
                }
                return rows;
            }
        } catch (SQLTimeoutException ex) {
            throw new SqlQueryException("query timeout", "HYT00");
        } catch (SQLException ex) {
            throw new SqlQueryException("query failed", ex.getSQLState());
        }
    }

    @Override
    public void close() {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // 忽略关闭异常
        }
    }

    /** 简单行实现。 */
    public static final class ArrayRow implements Row {
        private final Object[] values;

        public ArrayRow(Object[] values) {
            this.values = values;
        }

        @Override
        public Object get(int index) {
            return index >= 0 && index < values.length ? values[index] : null;
        }
    }
}