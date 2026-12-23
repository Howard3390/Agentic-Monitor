package com.agentic.monitor.probe;

import com.agentic.monitor.config.AppProperties;
import com.agentic.monitor.inventory.AssetConfig;
import com.agentic.monitor.inventory.AssetRegistry;
import com.agentic.monitor.inventory.InventoryException;
import com.agentic.monitor.observation.ObservationRepository;
import com.agentic.monitor.observation.StoredObservation;
import com.agentic.monitor.units.CapacityFormatter;
import com.agentic.monitor.util.Sanitizer;
import com.agentic.monitor.util.Times;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * 探针统一入口：资产校验 → 服务配置校验 → 限流/并发闸门 → 超时执行 → 记录观测。
 * 模型工具与直接探测接口复用同一套校验、限流、超时与审计逻辑。
 */
@Service
public class ProbeService {

    private final AssetRegistry assetRegistry;
    private final SnmpProbe snmpProbe;
    private final DockerProbe dockerProbe;
    private final MySqlProbe mySqlProbe;
    private final ProbeGate probeGate;
    private final ObservationRepository observationRepository;
    private final ExecutorService probeExecutor;
    private final AppProperties properties;

    public ProbeService(AssetRegistry assetRegistry,
                        SnmpProbe snmpProbe,
                        DockerProbe dockerProbe,
                        MySqlProbe mySqlProbe,
                        ProbeGate probeGate,
                        ObservationRepository observationRepository,
                        @Qualifier("probeExecutor") ExecutorService probeExecutor,
                        AppProperties properties) {
        this.assetRegistry = assetRegistry;
        this.snmpProbe = snmpProbe;
        this.dockerProbe = dockerProbe;
        this.mySqlProbe = mySqlProbe;
        this.probeGate = probeGate;
        this.observationRepository = observationRepository;
        this.probeExecutor = probeExecutor;
        this.properties = properties;
    }

    /**
     * 执行一次只读探针。
     *
     * @param reference 资产名或清单内唯一 IP
     * @param cancelled 任务取消标记（直接探测传 null）
     * @param deadline  任务截止时间（直接探测传 null）
     */
    public ProbeOutcome run(String reference, ProbeKind kind, String source, String taskId,
                            BooleanSupplier cancelled, Instant deadline) {
        String asset;
        AssetConfig config;
        try {
            asset = assetRegistry.resolve(reference);
            config = assetRegistry.get(asset);
        } catch (InventoryException ex) {
            return notRecorded(failure(reference, kind.observationKind(), ex.getErrorCode(), ex.getMessage(), null));
        }

        if (kind != ProbeKind.SNMP && config.service(kind.apiName()) == null) {
            return notRecorded(failure(asset, kind.observationKind(), "service_not_configured",
                    kind.apiName() + " is not configured for this asset", config.host()));
        }

        if (cancelled != null && cancelled.getAsBoolean()) {
            return notRecorded(failure(asset, kind.observationKind(), "cancelled", "probe cancelled", config.host()));
        }

        ProbeGate.Lease lease;
        try {
            lease = probeGate.acquire(asset);
        } catch (ProbeRejectedException ex) {
            return notRecorded(failure(asset, kind.observationKind(), ex.getErrorCode(), ex.getMessage(), config.host()));
        }

        Map<String, Object> observation;
        boolean aborted = false;
        try {
            long timeoutMs = properties.getProbeTimeout().toMillis();
            if (deadline != null) {
                long remaining = Duration.between(Instant.now(), deadline).toMillis();
                if (remaining <= 0) {
                    lease.close();
                    return notRecorded(failure(asset, kind.observationKind(), "probe_timeout",
                            kind.apiName() + " check failed: timeout", config.host()));
                }
                timeoutMs = Math.min(timeoutMs, remaining);
            }
            Future<Map<String, Object>> future;
            try {
                future = probeExecutor.submit(() -> executeProbe(kind, asset, config));
            } catch (RejectedExecutionException ex) {
                lease.close();
                return notRecorded(failure(asset, kind.observationKind(), "probe_busy",
                        "探针执行队列已满，请稍后再试", config.host()));
            }
            try {
                // 分片等待并周期性检查取消标记：任务取消/超时后尽快放弃探针并释放线程与许可
                long waitDeadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
                Map<String, Object> probeResult = null;
                while (probeResult == null) {
                    if (cancelled != null && cancelled.getAsBoolean()) {
                        future.cancel(true);
                        aborted = true;
                        probeResult = failure(asset, kind.observationKind(), "cancelled",
                                kind.apiName() + " check cancelled", config.host());
                        break;
                    }
                    long remainingNanos = waitDeadlineNanos - System.nanoTime();
                    if (remainingNanos <= 0) {
                        throw new TimeoutException();
                    }
                    long sliceNanos = Math.min(remainingNanos, TimeUnit.MILLISECONDS.toNanos(50));
                    try {
                        probeResult = future.get(sliceNanos, TimeUnit.NANOSECONDS);
                    } catch (TimeoutException sliceTimeout) {
                        // 切片超时：继续等待并检查取消标记
                    }
                }
                observation = probeResult;
            } catch (TimeoutException ex) {
                future.cancel(true);
                observation = failure(asset, kind.observationKind(), "probe_timeout",
                        kind.apiName() + " check failed: timeout", config.host());
            } catch (CancellationException ex) {
                aborted = true;
                observation = failure(asset, kind.observationKind(), "cancelled",
                        kind.apiName() + " check cancelled", config.host());
            } catch (InterruptedException ex) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                aborted = true;
                observation = failure(asset, kind.observationKind(), "cancelled",
                        kind.apiName() + " check cancelled", config.host());
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                if (cause instanceof ProbeInterruptedException) {
                    aborted = true;
                    observation = failure(asset, kind.observationKind(), "cancelled",
                            kind.apiName() + " check cancelled", config.host());
                } else {
                    // 原始异常可能包含连接串等敏感信息，只返回异常类型。
                    observation = failure(asset, kind.observationKind(), "probe_failed",
                            kind.apiName() + " check failed: " + Sanitizer.exceptionType(cause), config.host());
                }
            }
            if (!aborted && cancelled != null && cancelled.getAsBoolean()) {
                aborted = true;
            }
            if (!aborted && Thread.currentThread().isInterrupted()) {
                aborted = true;
            }
        } catch (RuntimeException ex) {
            lease.close();
            throw ex;
        } finally {
            lease.close();
        }

        if (aborted) {
            return notRecorded(observation);
        }
        return new ProbeOutcome(observation, record(asset, kind, observation, source, taskId), true);
    }

    private Map<String, Object> executeProbe(ProbeKind kind, String asset, AssetConfig config) {
        try {
            Map<String, Object> result = switch (kind) {
                case SNMP -> snmpProbe.probe(asset, config);
                case DOCKER -> dockerProbe.probe(asset, config);
                case MYSQL -> mySqlProbe.probe(asset, config);
            };
            return result == null ? failure(asset, kind.observationKind(), "probe_failed",
                    kind.apiName() + " check failed: empty result", config.host()) : result;
        } catch (ProbeInterruptedException ex) {
            throw ex;
        } catch (Exception ex) {
            return failure(asset, kind.observationKind(), "probe_failed",
                    kind.apiName() + " check failed: " + Sanitizer.exceptionType(ex), config.host());
        }
    }

    private Long record(String asset, ProbeKind kind, Map<String, Object> observation, String source, String taskId) {
        boolean ok = Boolean.TRUE.equals(observation.get("ok"));
        Instant checkedAt = parseCheckedAt(observation.get("checked_at"));
        List<String> warnings = readWarnings(observation.get("warnings"));
        String errorCode = observation.get("error_code") == null ? null : String.valueOf(observation.get("error_code"));
        String error = observation.get("error") == null ? null : String.valueOf(observation.get("error"));
        try {
            StoredObservation saved = observationRepository.save(new ObservationRepository.ObservationDraft(
                    asset, kind.observationKind(), ok, checkedAt, observation, warnings,
                    errorCode, Sanitizer.truncate(error, 500), source, taskId));
            return saved.id();
        } catch (RuntimeException ex) {
            // 观测写入失败不应掩盖本次探针结果。
            return null;
        }
    }

    private static Instant parseCheckedAt(Object value) {
        if (value != null) {
            try {
                return Instant.parse(String.valueOf(value));
            } catch (RuntimeException ignored) {
                // fallthrough
            }
        }
        return Times.nowSeconds();
    }

    @SuppressWarnings("unchecked")
    private static List<String> readWarnings(Object value) {
        if (value instanceof List<?> list) {
            List<String> warnings = new ArrayList<>();
            for (Object item : list) {
                warnings.add(String.valueOf(item));
            }
            return warnings;
        }
        return List.of();
    }

    private static ProbeOutcome notRecorded(Map<String, Object> observation) {
        return new ProbeOutcome(observation, null, false);
    }

    /** 构建安全的结构化失败观测。 */
    public static LinkedHashMap<String, Object> failure(String asset, String kindName, String errorCode,
                                                        String message, String host) {
        LinkedHashMap<String, Object> map = new LinkedHashMap<>();
        map.put("asset", asset);
        map.put("kind", kindName);
        if (host != null) {
            map.put("host", host);
        }
        map.put("ok", false);
        map.put("checked_at", Times.nowIso());
        map.put("error_code", errorCode);
        map.put("error", message);
        return map;
    }
}