package com.agentic.monitor.observation;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/** JDBC 实现的观测仓储（H2/MySQL 通用 SQL）。 */
@Repository
public class JdbcObservationRepository implements ObservationRepository {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<String>> LIST_TYPE = new TypeReference<>() {
    };
    private static final List<String> KIND_ORDER = List.of("snmp_v2c", "docker", "mysql");

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, ReentrantLock> assetLocks = new ConcurrentHashMap<>();

    public JdbcObservationRepository(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate,
                                     ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public StoredObservation save(ObservationDraft draft) {
        ReentrantLock lock = assetLocks.computeIfAbsent(draft.asset(), key -> new ReentrantLock());
        lock.lock();
        try {
            Instant createdAt = Instant.now();
            String dataJson = writeJson(draft.data() == null ? Map.of() : draft.data());
            String warningsJson = writeJson(draft.warnings() == null ? List.of() : draft.warnings());
            // 同一资产的"写入 + 裁剪"串行执行，保证并发写入顺序稳定。
            Long id = transactionTemplate.execute(status -> {
                KeyHolder keyHolder = new GeneratedKeyHolder();
                jdbcTemplate.update(connection -> {
                    PreparedStatement ps = connection.prepareStatement(
                            "INSERT INTO monitor_observation "
                                    + "(asset, kind, ok, checked_at, data, warnings, error_code, error_message, "
                                    + "source, task_id, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                            Statement.RETURN_GENERATED_KEYS);
                    ps.setString(1, draft.asset());
                    ps.setString(2, draft.kind());
                    ps.setBoolean(3, draft.ok());
                    ps.setTimestamp(4, Timestamp.from(draft.checkedAt()));
                    ps.setString(5, dataJson);
                    ps.setString(6, warningsJson);
                    ps.setString(7, truncate(draft.errorCode(), 64));
                    ps.setString(8, truncate(draft.errorMessage(), 512));
                    ps.setString(9, truncate(draft.source(), 16));
                    ps.setString(10, truncate(draft.taskId(), 64));
                    ps.setTimestamp(11, Timestamp.from(createdAt));
                    return ps;
                }, keyHolder);
                Number key = keyHolder.getKey();
                evictOldEntries(draft.asset());
                return key == null ? 0L : key.longValue();
            });
            return new StoredObservation(id == null ? 0L : id, draft.asset(), draft.kind(), draft.ok(),
                    draft.checkedAt(), draft.data() == null ? Map.of() : draft.data(),
                    draft.warnings() == null ? List.of() : draft.warnings(),
                    draft.errorCode(), draft.errorMessage(), draft.source(), draft.taskId(), createdAt);
        } finally {
            lock.unlock();
        }
    }

    private void evictOldEntries(String asset) {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM monitor_observation WHERE asset = ? ORDER BY checked_at DESC, id DESC",
                Long.class, asset);
        for (int index = PER_ASSET_LIMIT; index < ids.size(); index++) {
            jdbcTemplate.update("DELETE FROM monitor_observation WHERE id = ?", ids.get(index));
        }
    }

    @Override
    public List<StoredObservation> history(String asset) {
        return jdbcTemplate.query(
                "SELECT id, asset, kind, ok, checked_at, data, warnings, error_code, error_message, source, "
                        + "task_id, created_at FROM monitor_observation WHERE asset = ? "
                        + "ORDER BY checked_at ASC, id ASC",
                (rs, rowNum) -> mapRow(rs), asset);
    }

    @Override
    public List<StoredObservation> recent(String asset, int limit) {
        List<StoredObservation> all = history(asset);
        if (limit <= 0) {
            return List.of();
        }
        int from = Math.max(0, all.size() - limit);
        return new ArrayList<>(all.subList(from, all.size()));
    }

    @Override
    public List<StoredObservation> latestByKind(String asset) {
        List<StoredObservation> all = history(asset);
        Map<String, StoredObservation> latest = new LinkedHashMap<>();
        for (StoredObservation observation : all) {
            if (observation.kind() != null && KIND_ORDER.contains(observation.kind())) {
                latest.put(observation.kind(), observation);
            }
        }
        List<StoredObservation> result = new ArrayList<>();
        for (String kind : KIND_ORDER) {
            StoredObservation observation = latest.get(kind);
            if (observation != null) {
                result.add(observation);
            }
        }
        return result;
    }

    private StoredObservation mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        String dataJson = rs.getString("data");
        String warningsJson = rs.getString("warnings");
        Map<String, Object> data = readJson(dataJson, MAP_TYPE, new LinkedHashMap<>());
        List<String> warnings = readJson(warningsJson, LIST_TYPE, List.of());
        Timestamp checkedAt = rs.getTimestamp("checked_at");
        Timestamp createdAt = rs.getTimestamp("created_at");
        return new StoredObservation(
                rs.getLong("id"),
                rs.getString("asset"),
                rs.getString("kind"),
                rs.getBoolean("ok"),
                checkedAt == null ? Instant.EPOCH : checkedAt.toInstant(),
                data,
                warnings,
                rs.getString("error_code"),
                rs.getString("error_message"),
                rs.getString("source"),
                rs.getString("task_id"),
                createdAt == null ? Instant.EPOCH : createdAt.toInstant());
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("无法序列化观测数据");
        }
    }

    private <T> T readJson(String json, TypeReference<T> type, T fallback) {
        if (json == null || json.isBlank()) {
            return fallback;
        }
        try {
            T value = objectMapper.readValue(json, type);
            return value == null ? fallback : value;
        } catch (Exception ex) {
            return fallback;
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    @SuppressWarnings("unused")
    private static <T, R> R mapNullable(T value, Function<T, R> mapper) {
        return value == null ? null : mapper.apply(value);
    }
}