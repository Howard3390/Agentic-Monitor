package com.agentic.monitor.task;

import com.agentic.monitor.util.Sanitizer;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/** JDBC 实现的工具调用记录仓储。 */
@Repository
public class JdbcToolCallRepository implements ToolCallRepository {

    private final JdbcTemplate jdbcTemplate;

    public JdbcToolCallRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public boolean insert(ToolCallRecord record) {
        try {
            jdbcTemplate.update(
                    "INSERT INTO monitor_tool_call (task_id, round, call_id, tool_name, asset, started_at, "
                            + "duration_ms, status, error_code, summary) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    record.taskId(), record.round(), record.callId(), record.toolName(),
                    Sanitizer.truncate(record.asset(), 128), ts(record.startedAt()), record.durationMs(),
                    record.status(), Sanitizer.truncate(record.errorCode(), 64),
                    Sanitizer.truncate(record.summary(), 500));
            return true;
        } catch (DuplicateKeyException ex) {
            // 同一任务同一 callId 已记录，幂等跳过
            return false;
        }
    }

    @Override
    public List<ToolCallRecord> findByTaskId(String taskId) {
        return jdbcTemplate.query(
                "SELECT task_id, round, call_id, tool_name, asset, started_at, duration_ms, status, error_code, "
                        + "summary FROM monitor_tool_call WHERE task_id = ? ORDER BY id ASC",
                (rs, rowNum) -> new ToolCallRecord(
                        rs.getString("task_id"),
                        rs.getInt("round"),
                        rs.getString("call_id"),
                        rs.getString("tool_name"),
                        rs.getString("asset"),
                        instant(rs.getTimestamp("started_at")),
                        rs.getLong("duration_ms"),
                        rs.getString("status"),
                        rs.getString("error_code"),
                        rs.getString("summary")),
                taskId);
    }

    @Override
    public int countByTaskId(String taskId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM monitor_tool_call WHERE task_id = ?", Integer.class, taskId);
        return count == null ? 0 : count;
    }

    private static Timestamp ts(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}