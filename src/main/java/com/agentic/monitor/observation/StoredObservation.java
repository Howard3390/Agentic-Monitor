package com.agentic.monitor.observation;

import com.agentic.monitor.units.CapacityFormatter;
import com.agentic.monitor.util.Times;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 一条已保存的资产观测：data 保留内部数值（*_gib 等），对外展示时再转换为 *_size。 */
public record StoredObservation(
        long id,
        String asset,
        String kind,
        boolean ok,
        Instant checkedAt,
        Map<String, Object> data,
        List<String> warnings,
        String errorCode,
        String errorMessage,
        String source,
        String taskId,
        Instant createdAt) {

    /** 对外公开视图：id、source、public_units（*_size 文本），不修改原始保存数据。 */
    public Map<String, Object> toPublicMap() {
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("source", source);
        Object converted = CapacityFormatter.publicUnits(data);
        if (converted instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        result.put("asset", asset);
        result.put("kind", kind);
        result.put("ok", ok);
        result.put("checked_at", Times.iso(checkedAt));
        if (warnings != null && !warnings.isEmpty()) {
            result.put("warnings", warnings);
        }
        return result;
    }
}