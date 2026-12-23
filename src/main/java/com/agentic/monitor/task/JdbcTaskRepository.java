package com.agentic.monitor.task;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** JDBC 实现的任务仓储（H2 与 MySQL 通用 SQL）。 */
@Repository
public class JdbcTaskRepository implements TaskRepository {

    private final JdbcTemplate jdbcTemplate;

    public JdbcTaskRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void insert(TaskSnapshot snapshot) {
        jdbcTemplate.update(
                "INSERT INTO monitor_task (id, session_id, question, status, created_at, started_at, finished_at, "
                        + "model, rounds, prompt_tokens, completion_tokens, total_tokens, usage_known, "
                        + "model_duration_ms, error_code, error_message, answer, observation_refs) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                snapshot.id(), snapshot.sessionId(), snapshot.question(), snapshot.status().name(),
                ts(snapshot.createdAt()), ts(snapshot.startedAt()), ts(snapshot.finishedAt()),
                snapshot.model(), snapshot.rounds(), snapshot.promptTokens(), snapshot.completionTokens(),
                snapshot.totalTokens(), snapshot.usageKnown(), snapshot.modelDurationMs(),
                snapshot.errorCode(), snapshot.errorMessage(), snapshot.answer(), snapshot.observationRefsJson());
    }

    @Override
    public boolean markRunning(String taskId, Instant startedAt) {
        int updated = jdbcTemplate.update(
                "UPDATE monitor_task SET status = 'RUNNING', started_at = ? WHERE id = ? AND status = 'QUEUED'",
                ts(startedAt), taskId);
        return updated > 0;
    }

    @Override
    public boolean finish(TaskSnapshot snapshot) {
        int updated = jdbcTemplate.update(
                "UPDATE monitor_task SET status = ?, started_at = ?, finished_at = ?, rounds = ?, "
                        + "prompt_tokens = ?, completion_tokens = ?, total_tokens = ?, usage_known = ?, "
                        + "model_duration_ms = ?, error_code = ?, error_message = ?, answer = ?, observation_refs = ? "
                        + "WHERE id = ? AND status IN ('QUEUED', 'RUNNING')",
                snapshot.status().name(), ts(snapshot.startedAt()), ts(snapshot.finishedAt()),
                snapshot.rounds(), snapshot.promptTokens(), snapshot.completionTokens(), snapshot.totalTokens(),
                snapshot.usageKnown(), snapshot.modelDurationMs(), snapshot.errorCode(), snapshot.errorMessage(),
                snapshot.answer(), snapshot.observationRefsJson(), snapshot.id());
        return updated > 0;
    }

    @Override
    public Optional<TaskSnapshot> findById(String taskId) {
        List<TaskSnapshot> rows = jdbcTemplate.query(
                "SELECT id, session_id, question, status, created_at, started_at, finished_at, model, rounds, "
                        + "prompt_tokens, completion_tokens, total_tokens, usage_known, model_duration_ms, "
                        + "error_code, error_message, answer, observation_refs FROM monitor_task WHERE id = ?",
                (rs, rowNum) -> new TaskSnapshot(
                        rs.getString("id"),
                        rs.getString("session_id"),
                        rs.getString("question"),
                        TaskStatus.valueOf(rs.getString("status")),
                        instant(rs.getTimestamp("created_at")),
                        instant(rs.getTimestamp("started_at")),
                        instant(rs.getTimestamp("finished_at")),
                        rs.getString("model"),
                        rs.getInt("rounds"),
                        nullableInt(rs.getObject("prompt_tokens")),
                        nullableInt(rs.getObject("completion_tokens")),
                        nullableInt(rs.getObject("total_tokens")),
                        rs.getBoolean("usage_known"),
                        rs.getObject("model_duration_ms") == null ? null : rs.getLong("model_duration_ms"),
                        rs.getString("error_code"),
                        rs.getString("error_message"),
                        rs.getString("answer"),
                        rs.getString("observation_refs")),
                taskId);
        return rows.stream().findFirst();
    }

    @Override
    public int markInterrupted(Instant now) {
        return jdbcTemplate.update(
                "UPDATE monitor_task SET status = 'FAILED', error_code = 'app_restart', "
                        + "error_message = ?, finished_at = ? WHERE status IN ('QUEUED', 'RUNNING')",
                "应用重启，任务中断", ts(now));
    }

    private static Timestamp ts(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static Integer nullableInt(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }
}