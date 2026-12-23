package com.agentic.monitor.observation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JdbcObservationRepositoryTest {

    private JdbcObservationRepository repository;
    private static int counter = 0;

    @BeforeEach
    void setUp() throws Exception {
        String name = "obs_" + (++counter) + "_" + UUID.randomUUID().toString().replace("-", "");
        DataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + name + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/schema-h2.sql"));
        }
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        TransactionTemplate transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        repository = new JdbcObservationRepository(jdbcTemplate, transactionTemplate, new ObjectMapper());
    }

    private ObservationRepository.ObservationDraft draft(String asset, String kind, boolean ok, Instant checkedAt,
                                                         Map<String, Object> data) {
        return new ObservationRepository.ObservationDraft(asset, kind, ok, checkedAt, data, List.of(),
                ok ? null : "probe_timeout", ok ? null : "docker check failed: timeout", "AGENT", "task-1");
    }

    @Test
    void persistentObservationMemoryRoundTrips() {
        LinkedHashMap<String, Object> data = new LinkedHashMap<>();
        data.put("asset", "host");
        data.put("kind", "snmp_v2c");
        data.put("ok", true);
        data.put("cpu", new LinkedHashMap<>(Map.of("utilization_percent", 5)));
        Instant checkedAt = Instant.parse("2026-01-01T00:00:00Z");
        StoredObservation saved = repository.save(draft("host", "snmp_v2c", true, checkedAt, data));
        assertTrue(saved.id() > 0);

        List<StoredObservation> history = repository.history("host");
        assertEquals(1, history.size());
        StoredObservation loaded = repository.recent("host", 1).get(0);
        assertEquals("host", loaded.asset());
        assertEquals("snmp_v2c", loaded.kind());
        assertTrue(loaded.ok());
        assertEquals(checkedAt, loaded.checkedAt());
        assertEquals(5, ((Number) ((Map<?, ?>) loaded.data().get("cpu")).get("utilization_percent")).intValue());
        Map<String, Object> publicMap = loaded.toPublicMap();
        assertEquals("2026-01-01T00:00:00Z", publicMap.get("checked_at"));
        assertEquals("AGENT", publicMap.get("source"));
        assertNotNull(publicMap.get("id"));
    }

    @Test
    void perAssetLimitKeepsLatestTwentyWithStableOrder() {
        Instant base = Instant.parse("2026-01-01T00:00:00Z");
        for (int index = 0; index < 25; index++) {
            LinkedHashMap<String, Object> data = new LinkedHashMap<>();
            data.put("seq", index);
            repository.save(draft("host", "snmp_v2c", true, base.plusSeconds(index), data));
        }
        repository.save(draft("other", "snmp_v2c", true, base.plusSeconds(999), Map.of("seq", 999)));

        List<StoredObservation> history = repository.history("host");
        assertEquals(20, history.size());
        assertEquals(base.plusSeconds(5), history.get(0).checkedAt());
        assertEquals(base.plusSeconds(24), history.get(19).checkedAt());
        for (int index = 1; index < history.size(); index++) {
            assertTrue(history.get(index).id() > history.get(index - 1).id());
        }
        List<StoredObservation> toolHistory = repository.historyForTool("host");
        assertEquals(5, toolHistory.size());
        assertEquals(base.plusSeconds(20), toolHistory.get(0).checkedAt());
        assertEquals(1, repository.history("other").size());
    }

    @Test
    void concurrentWritesProduceDeterministicOrder() throws Exception {
        Instant base = Instant.parse("2026-02-01T00:00:00Z");
        int threads = 3;
        int perThread = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<Throwable> errors = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int thread = 0; thread < threads; thread++) {
            int threadId = thread;
            pool.submit(() -> {
                try {
                    start.await();
                    for (int index = 0; index < perThread; index++) {
                        LinkedHashMap<String, Object> data = new LinkedHashMap<>();
                        data.put("thread", threadId);
                        data.put("index", index);
                        // 同一时间戳并发写入，由自增 id 提供稳定顺序
                        repository.save(draft("host", "snmp_v2c", true, base.plusSeconds(index), data));
                    }
                } catch (Throwable error) {
                    errors.add(error);
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(20, TimeUnit.SECONDS));
        pool.shutdownNow();
        assertTrue(errors.isEmpty(), "concurrent saves must not fail: " + errors);

        List<StoredObservation> history = repository.history("host");
        assertEquals(20, history.size());
        Long maxId = repository.history("host").stream().mapToLong(StoredObservation::id).max().orElseThrow();
        LinkedHashMap<String, Object> lastData = new LinkedHashMap<>();
        lastData.put("seq", 999);
        StoredObservation last = repository.save(draft("host", "snmp_v2c", true, base.plusSeconds(100), lastData));
        assertEquals(last.id(), repository.history("host").get(19).id());
        assertTrue(last.id() > maxId);
        // 顺序永远按 (checked_at, id) 递增
        List<StoredObservation> ordered = repository.history("host");
        for (int index = 1; index < ordered.size(); index++) {
            StoredObservation previous = ordered.get(index - 1);
            StoredObservation current = ordered.get(index);
            int compared = previous.checkedAt().compareTo(current.checkedAt());
            assertTrue(compared < 0 || (compared == 0 && previous.id() < current.id()));
        }
    }

    @Test
    void latestByKindAndPublicConversionKeepOriginalValues() {
        Instant base = Instant.parse("2026-03-01T00:00:00Z");
        LinkedHashMap<String, Object> snmp = new LinkedHashMap<>();
        snmp.put("memory", new LinkedHashMap<>(Map.of("available_gib", 4.0)));
        snmp.put("disks", new ArrayList<>(List.of(new LinkedHashMap<>(Map.of("available_gib", 0.000031)))));
        repository.save(draft("host", "snmp_v2c", true, base, snmp));
        repository.save(draft("host", "mysql", true, base.plusSeconds(1), new LinkedHashMap<>(Map.of("version", "8.0.36"))));
        repository.save(draft("host", "docker", true, base.plusSeconds(2), new LinkedHashMap<>(Map.of("docker_version", "24.0.7"))));
        LinkedHashMap<String, Object> snmpNewer = new LinkedHashMap<>();
        snmpNewer.put("memory", new LinkedHashMap<>(Map.of("available_gib", 2.0)));
        repository.save(draft("host", "snmp_v2c", true, base.plusSeconds(3), snmpNewer));

        List<StoredObservation> latest = repository.latestByKind("host");
        assertEquals(List.of("snmp_v2c", "docker", "mysql"), latest.stream().map(StoredObservation::kind).toList());
        assertEquals(base.plusSeconds(3), latest.get(0).checkedAt());

        StoredObservation original = repository.history("host").get(0);
        Map<?, ?> originalMemory = (Map<?, ?>) original.data().get("memory");
        assertEquals(4.0, ((Number) originalMemory.get("available_gib")).doubleValue());
        assertFalse(originalMemory.containsKey("available_size"));

        Map<String, Object> publicMap = original.toPublicMap();
        Map<?, ?> publicMemory = (Map<?, ?>) publicMap.get("memory");
        assertEquals("4.29 GB", publicMemory.get("available_size"));
        assertFalse(publicMemory.containsKey("available_gib"));
        Map<?, ?> disk = (Map<?, ?>) ((List<?>) publicMap.get("disks")).get(0);
        assertEquals("0.033 MB", disk.get("available_size"));
        // 再次读取仍为原始内部数值，没有被转换改写
        Map<?, ?> rereadMemory = (Map<?, ?>) repository.history("host").get(0).data().get("memory");
        assertEquals(4.0, ((Number) rereadMemory.get("available_gib")).doubleValue());
    }

    @Test
    void failedObservationsRetainSafeErrorInfo() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("asset", "host");
        data.put("kind", "docker");
        data.put("ok", false);
        data.put("error_code", "probe_timeout");
        data.put("error", "docker check failed: timeout");
        StoredObservation saved = repository.save(new ObservationRepository.ObservationDraft(
                "host", "docker", false, Instant.parse("2026-04-01T00:00:00Z"), data,
                List.of("warning-a"), "probe_timeout", "docker check failed: timeout", "DIRECT", null));
        StoredObservation loaded = repository.recent("host", 5).get(0);
        assertFalse(loaded.ok());
        assertEquals("probe_timeout", loaded.errorCode());
        assertEquals(List.of("warning-a"), loaded.warnings());
        Map<String, Object> publicMap = loaded.toPublicMap();
        assertEquals(false, publicMap.get("ok"));
        assertEquals("probe_timeout", publicMap.get("error_code"));
        assertEquals(List.of("warning-a"), publicMap.get("warnings"));
        assertEquals(saved.id(), publicMap.get("id"));
    }
}