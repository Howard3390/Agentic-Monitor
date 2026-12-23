package com.agentic.monitor.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** 应用配置（前缀 app.*），默认值与 README 保持一致。 */
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    /** demo 或 live；用于显示与校验。 */
    private String mode = "demo";
    /** 资产清单路径：classpath:... 或文件路径。 */
    private String inventoryPath = "classpath:demo/inventory-demo.json";
    /** 单个任务总超时（含排队时间）。 */
    private Duration taskTimeout = Duration.ofSeconds(120);
    /** 单轮模型调用超时。 */
    private Duration modelRoundTimeout = Duration.ofSeconds(60);
    /** 单次探针执行超时（不含限流/排队拒绝）。 */
    private Duration probeTimeout = Duration.ofSeconds(30);

    private Limits limits = new Limits();
    private Session session = new Session();
    private Events events = new Events();
    private Demo demo = new Demo();

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public String getInventoryPath() {
        return inventoryPath;
    }

    public void setInventoryPath(String inventoryPath) {
        this.inventoryPath = inventoryPath;
    }

    public Duration getTaskTimeout() {
        return taskTimeout;
    }

    public void setTaskTimeout(Duration taskTimeout) {
        this.taskTimeout = taskTimeout;
    }

    public Duration getModelRoundTimeout() {
        return modelRoundTimeout;
    }

    public void setModelRoundTimeout(Duration modelRoundTimeout) {
        this.modelRoundTimeout = modelRoundTimeout;
    }

    public Duration getProbeTimeout() {
        return probeTimeout;
    }

    public void setProbeTimeout(Duration probeTimeout) {
        this.probeTimeout = probeTimeout;
    }

    public Limits getLimits() {
        return limits;
    }

    public void setLimits(Limits limits) {
        this.limits = limits;
    }

    public Session getSession() {
        return session;
    }

    public void setSession(Session session) {
        this.session = session;
    }

    public Events getEvents() {
        return events;
    }

    public void setEvents(Events events) {
        this.events = events;
    }

    public Demo getDemo() {
        return demo;
    }

    public void setDemo(Demo demo) {
        this.demo = demo;
    }

    /** 并发与限流配置。 */
    public static class Limits {
        /** 同时运行的任务数（有界线程池大小）。 */
        private int maxConcurrentTasks = 4;
        /** 等待执行的任务队列长度。 */
        private int queueCapacity = 16;
        /** 同时执行的探针数。 */
        private int maxConcurrentProbes = 8;
        /** 等待执行的探针队列长度。 */
        private int probeQueueCapacity = 16;
        /** 单个资产同时执行的探针数量。 */
        private int perAssetConcurrency = 1;
        /** 单个资产每分钟允许的探针请求次数。 */
        private int perAssetRequestsPerMinute = 20;
        /** 模型调用线程上限。 */
        private int maxConcurrentModelCalls = 8;

        public int getMaxConcurrentTasks() {
            return maxConcurrentTasks;
        }

        public void setMaxConcurrentTasks(int maxConcurrentTasks) {
            this.maxConcurrentTasks = maxConcurrentTasks;
        }

        public int getQueueCapacity() {
            return queueCapacity;
        }

        public void setQueueCapacity(int queueCapacity) {
            this.queueCapacity = queueCapacity;
        }

        public int getMaxConcurrentProbes() {
            return maxConcurrentProbes;
        }

        public void setMaxConcurrentProbes(int maxConcurrentProbes) {
            this.maxConcurrentProbes = maxConcurrentProbes;
        }

        public int getProbeQueueCapacity() {
            return probeQueueCapacity;
        }

        public void setProbeQueueCapacity(int probeQueueCapacity) {
            this.probeQueueCapacity = probeQueueCapacity;
        }

        public int getPerAssetConcurrency() {
            return perAssetConcurrency;
        }

        public void setPerAssetConcurrency(int perAssetConcurrency) {
            this.perAssetConcurrency = perAssetConcurrency;
        }

        public int getPerAssetRequestsPerMinute() {
            return perAssetRequestsPerMinute;
        }

        public void setPerAssetRequestsPerMinute(int perAssetRequestsPerMinute) {
            this.perAssetRequestsPerMinute = perAssetRequestsPerMinute;
        }

        public int getMaxConcurrentModelCalls() {
            return maxConcurrentModelCalls;
        }

        public void setMaxConcurrentModelCalls(int maxConcurrentModelCalls) {
            this.maxConcurrentModelCalls = maxConcurrentModelCalls;
        }
    }

    /** 会话上下文上限。 */
    public static class Session {
        /** 保留的最近问答对数。 */
        private int maxExchanges = 6;
        /** 保留的历史上下文字符上限。 */
        private int maxContextChars = 12000;

        public int getMaxExchanges() {
            return maxExchanges;
        }

        public void setMaxExchanges(int maxExchanges) {
            this.maxExchanges = maxExchanges;
        }

        public int getMaxContextChars() {
            return maxContextChars;
        }

        public void setMaxContextChars(int maxContextChars) {
            this.maxContextChars = maxContextChars;
        }
    }

    /** 事件存储上限。 */
    public static class Events {
        private int maxPerTask = 500;

        public int getMaxPerTask() {
            return maxPerTask;
        }

        public void setMaxPerTask(int maxPerTask) {
            this.maxPerTask = maxPerTask;
        }
    }

    /** demo 模式模拟延迟（测试中置 0 以加速）。 */
    public static class Demo {
        private long probeDelayMs = 350;
        private long slowProbeDelayMs = 2500;
        private long modelDelayMs = 120;
        /** demo 中网卡两次采样的等待时间（真实 live 固定约 1 秒）。 */
        private long snmpSampleWindowMs = 200;

        public long getProbeDelayMs() {
            return probeDelayMs;
        }

        public void setProbeDelayMs(long probeDelayMs) {
            this.probeDelayMs = probeDelayMs;
        }

        public long getSlowProbeDelayMs() {
            return slowProbeDelayMs;
        }

        public void setSlowProbeDelayMs(long slowProbeDelayMs) {
            this.slowProbeDelayMs = slowProbeDelayMs;
        }

        public long getModelDelayMs() {
            return modelDelayMs;
        }

        public void setModelDelayMs(long modelDelayMs) {
            this.modelDelayMs = modelDelayMs;
        }

        public long getSnmpSampleWindowMs() {
            return snmpSampleWindowMs;
        }

        public void setSnmpSampleWindowMs(long snmpSampleWindowMs) {
            this.snmpSampleWindowMs = snmpSampleWindowMs;
        }
    }
}