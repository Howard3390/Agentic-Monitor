package com.agentic.monitor.support;

import com.agentic.monitor.observation.ObservationRepository;
import com.agentic.monitor.observation.StoredObservation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** 测试用内存观测仓储：行为与 JDBC 实现一致（每资产保留最近 20 次，按时间与 id 排序）。 */
public class InMemoryObservationRepository implements ObservationRepository {

    private final Map<String, List<StoredObservation>> byAsset = new LinkedHashMap<>();
    private final AtomicLong ids = new AtomicLong();

    @Override
    public synchronized StoredObservation save(ObservationDraft draft) {
        StoredObservation observation = new StoredObservation(ids.incrementAndGet(), draft.asset(), draft.kind(),
                draft.ok(), draft.checkedAt(), draft.data() == null ? Map.of() : new LinkedHashMap<>(draft.data()),
                draft.warnings() == null ? List.of() : List.copyOf(draft.warnings()), draft.errorCode(),
                draft.errorMessage(), draft.source(), draft.taskId(), Instant.now());
        List<StoredObservation> entries = byAsset.computeIfAbsent(draft.asset(), key -> new ArrayList<>());
        entries.add(observation);
        entries.sort((left, right) -> {
            int compared = left.checkedAt().compareTo(right.checkedAt());
            return compared != 0 ? compared : Long.compare(left.id(), right.id());
        });
        while (entries.size() > PER_ASSET_LIMIT) {
            entries.remove(0);
        }
        return observation;
    }

    @Override
    public synchronized List<StoredObservation> history(String asset) {
        return List.copyOf(byAsset.getOrDefault(asset, List.of()));
    }

    @Override
    public List<StoredObservation> recent(String asset, int limit) {
        List<StoredObservation> all = history(asset);
        if (limit <= 0) {
            return List.of();
        }
        return new ArrayList<>(all.subList(Math.max(0, all.size() - limit), all.size()));
    }

    @Override
    public synchronized List<StoredObservation> latestByKind(String asset) {
        Map<String, StoredObservation> latest = new LinkedHashMap<>();
        for (StoredObservation observation : byAsset.getOrDefault(asset, List.of())) {
            latest.put(observation.kind(), observation);
        }
        List<StoredObservation> result = new ArrayList<>();
        for (String kind : List.of("snmp_v2c", "docker", "mysql")) {
            StoredObservation observation = latest.get(kind);
            if (observation != null) {
                result.add(observation);
            }
        }
        return result;
    }
}