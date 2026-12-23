package com.agentic.monitor.config;

import com.agentic.monitor.inventory.AssetRegistry;
import com.agentic.monitor.inventory.InventoryLoader;
import com.agentic.monitor.probe.EnvProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.nio.file.Path;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** demo 与 live 共用的基础设施 bean。 */
@Configuration
public class CoreConfiguration {

    @Bean
    public AssetRegistry assetRegistry(AppProperties properties, ObjectMapper objectMapper) {
        String path = properties.getInventoryPath();
        if (path != null && path.startsWith("classpath:")) {
            return InventoryLoader.loadClasspath(path.substring("classpath:".length()), objectMapper);
        }
        return InventoryLoader.load(Path.of(path == null ? "inventory.json" : path), objectMapper);
    }

    /** live 探针通过 Spring Environment 读取连接参数（系统环境变量优先于 .env，再优先于配置文件）。 */
    @Bean
    public EnvProvider envProvider(Environment environment) {
        return environment::getProperty;
    }

    @Bean(name = "probeExecutor", destroyMethod = "shutdownNow")
    public ThreadPoolExecutor probeExecutor(AppProperties properties) {
        int maxThreads = Math.max(1, properties.getLimits().getMaxConcurrentProbes());
        int queueCapacity = Math.max(0, properties.getLimits().getProbeQueueCapacity());
        BlockingQueue<Runnable> queue = queueCapacity == 0
                ? new SynchronousQueue<>() : new ArrayBlockingQueue<>(queueCapacity);
        AtomicInteger counter = new AtomicInteger();
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "probe-worker-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        return new ThreadPoolExecutor(maxThreads, maxThreads, 0L, TimeUnit.MILLISECONDS, queue,
                factory, new ThreadPoolExecutor.AbortPolicy());
    }
}