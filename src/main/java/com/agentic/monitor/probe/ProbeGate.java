package com.agentic.monitor.probe;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/**
 * 探针资源闸门：按资产限制同时执行的探针数量，并限制每资产每分钟的请求次数。
 * 超限直接拒绝并返回结构化错误码，不无限排队。
 */
@Component
public class ProbeGate {

    private static final long WINDOW_MILLIS = 60_000L;

    private final int perAssetConcurrency;
    private final int perAssetRequestsPerMinute;
    private final LongSupplier clockMillis;
    private final ConcurrentHashMap<String, Semaphore> semaphores = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Deque<Long>> requestWindows = new ConcurrentHashMap<>();

    @Autowired
    public ProbeGate(@Value("${app.limits.per-asset-concurrency:1}") int perAssetConcurrency,
                     @Value("${app.limits.per-asset-requests-per-minute:20}") int perAssetRequestsPerMinute) {
        this(perAssetConcurrency, perAssetRequestsPerMinute, System::currentTimeMillis);
    }

    public ProbeGate(int perAssetConcurrency, int perAssetRequestsPerMinute, LongSupplier clockMillis) {
        this.perAssetConcurrency = Math.max(1, perAssetConcurrency);
        this.perAssetRequestsPerMinute = Math.max(1, perAssetRequestsPerMinute);
        this.clockMillis = clockMillis;
    }

    /** 获取一次探针执行配额；被拒绝时抛出 ProbeRejectedException(rate_limited / asset_busy)。 */
    public Lease acquire(String asset) {
        long now = clockMillis.getAsLong();
        Deque<Long> window = requestWindows.computeIfAbsent(asset, key -> new ArrayDeque<>());
        synchronized (window) {
            while (!window.isEmpty() && now - window.peekFirst() >= WINDOW_MILLIS) {
                window.pollFirst();
            }
            if (window.size() >= perAssetRequestsPerMinute) {
                throw new ProbeRejectedException("rate_limited",
                        "该资产请求过于频繁，请稍后再试（限制 " + perAssetRequestsPerMinute + " 次/分钟）");
            }
            window.addLast(now);
        }
        Semaphore semaphore = semaphores.computeIfAbsent(asset, key -> new Semaphore(perAssetConcurrency));
        if (!semaphore.tryAcquire()) {
            throw new ProbeRejectedException("asset_busy", "该资产已有探针在执行，请稍后再试");
        }
        return new Lease(semaphore);
    }

    /** 探针执行许可；close 幂等。 */
    public static final class Lease implements AutoCloseable {
        private final Semaphore semaphore;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private Lease(Semaphore semaphore) {
            this.semaphore = semaphore;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                semaphore.release();
            }
        }
    }
}