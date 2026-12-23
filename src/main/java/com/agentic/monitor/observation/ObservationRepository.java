package com.agentic.monitor.observation;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 观测历史仓储：每资产保留最近 20 次，按时间与自增 id 稳定排序。 */
public interface ObservationRepository {

    int PER_ASSET_LIMIT = 20;
    int HISTORY_LIMIT = 5;

    /** 保存一次观测（成功或失败），并裁剪到每资产最近 20 次。 */
    StoredObservation save(ObservationDraft draft);

    /** 该资产当前保留的全部观测（按 checked_at、id 升序）。 */
    List<StoredObservation> history(String asset);

    /** 最近 limit 条观测（升序返回，最后一条为最新）。 */
    List<StoredObservation> recent(String asset, int limit);

    /** 观测历史工具：最近五次，升序。 */
    default List<StoredObservation> historyForTool(String asset) {
        return recent(asset, HISTORY_LIMIT);
    }

    /** 按 kind 各取最新一条（顺序 snmp_v2c、docker、mysql）。 */
    List<StoredObservation> latestByKind(String asset);

    record ObservationDraft(
            String asset,
            String kind,
            boolean ok,
            Instant checkedAt,
            Map<String, Object> data,
            List<String> warnings,
            String errorCode,
            String errorMessage,
            String source,
            String taskId) {
    }
}