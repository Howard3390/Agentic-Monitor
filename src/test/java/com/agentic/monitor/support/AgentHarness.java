package com.agentic.monitor.support;

import com.agentic.monitor.agent.DiagnosticAgent;
import com.agentic.monitor.agent.ModelInvoker;
import com.agentic.monitor.agent.ToolExecutor;
import com.agentic.monitor.agent.ToolRegistry;
import com.agentic.monitor.config.AppProperties;
import com.agentic.monitor.inventory.AssetRegistry;
import com.agentic.monitor.inventory.InventoryLoader;
import com.agentic.monitor.model.AgentScopeScriptedModel;
import com.agentic.monitor.model.ChatMessage;
import com.agentic.monitor.model.ModelClient;
import com.agentic.monitor.probe.ProbeGate;
import com.agentic.monitor.probe.ProbeService;
import com.agentic.monitor.skill.SkillRegistry;
import com.agentic.monitor.task.TaskExecution;
import com.agentic.monitor.task.TaskRuntime;
import com.agentic.monitor.util.Times;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * 测试装配：真实的 Agent 循环、工具校验、ProbeService（限流/超时/记录）与内存仓储，
 * 仅替换模型客户端（脚本化）与三种探针（返回固定夹具），不连接任何真实设备或模型。
 */
public class AgentHarness implements AutoCloseable {

    public final ObjectMapper mapper = new ObjectMapper();
    public final AssetRegistry registry;
    public final ScriptedTestModel model = new ScriptedTestModel();
    public final List<String> probeCalls = Collections.synchronizedList(new ArrayList<>());
    public final InMemoryObservationRepository observations = new InMemoryObservationRepository();
    public final InMemoryToolCallRepository toolCalls = new InMemoryToolCallRepository();
    public final ToolRegistry toolRegistry = new ToolRegistry();
    public final SkillRegistry skills = new SkillRegistry();
    public final AppProperties properties = new AppProperties();
    public final ExecutorService probeExecutor = Executors.newFixedThreadPool(2);
    public final ModelClient modelClient;
    public final ToolExecutor toolExecutor;
    public final DiagnosticAgent agent;

    public volatile Function<String, Map<String, Object>> snmp =
            asset -> observation(asset, "snmp_v2c");
    public volatile Function<String, Map<String, Object>> docker =
            asset -> observation(asset, "docker");
    public volatile Function<String, Map<String, Object>> mysql =
            asset -> observation(asset, "mysql");

    private int taskSequence = 0;

    public AgentHarness() {
        this("demo/inventory-demo.json");
    }

    public AgentHarness(String inventoryResource) {
        this.registry = InventoryLoader.loadClasspath(inventoryResource, mapper);
        properties.getDemo().setProbeDelayMs(0);
        properties.getDemo().setSlowProbeDelayMs(0);
        properties.getDemo().setModelDelayMs(0);
        ProbeGate gate = new ProbeGate(8, 10000, System::currentTimeMillis);
        ProbeService probeService = new ProbeService(registry,
                (asset, config) -> {
                    probeCalls.add("snmp:" + asset);
                    return snmp.apply(asset);
                },
                (asset, config) -> {
                    probeCalls.add("docker:" + asset);
                    return docker.apply(asset);
                },
                (asset, config) -> {
                    probeCalls.add("mysql:" + asset);
                    return mysql.apply(asset);
                },
                gate, observations, probeExecutor, properties);
        this.toolExecutor = new ToolExecutor(toolRegistry, skills, registry, probeService, observations, mapper);
        ModelInvoker invoker = new ModelInvoker(properties);
        this.modelClient = new ModelClient() {
            @Override
            public String name() {
                return "test-model";
            }

            @Override
            public boolean demo() {
                return true;
            }

            @Override
            public io.agentscope.core.model.Model model() {
                return new AgentScopeScriptedModel(model::complete, "test-model");
            }
        };
        this.agent = new DiagnosticAgent(toolRegistry, toolExecutor, invoker, registry, modelClient, mapper);
    }

    /** 构造符合公共要求的固定观测夹具（每次返回新的可变 Map）。 */
    public static LinkedHashMap<String, Object> observation(String asset, String kind) {
        LinkedHashMap<String, Object> base = new LinkedHashMap<>();
        base.put("asset", asset);
        base.put("kind", kind);
        base.put("ok", true);
        base.put("checked_at", Times.nowIso());
        switch (kind) {
            case "snmp_v2c" -> {
                LinkedHashMap<String, Object> cpu = new LinkedHashMap<>();
                cpu.put("idle_percent", 99);
                cpu.put("utilization_percent", 1);
                cpu.put("window", "约过去一分钟");
                base.put("cpu", cpu);
                LinkedHashMap<String, Object> memory = new LinkedHashMap<>();
                memory.put("total_gib", 4.0);
                memory.put("free_gib", 1.0);
                memory.put("available_gib", 2.0);
                memory.put("free_percent", 25.0);
                memory.put("available_percent", 50.0);
                memory.put("note", "容量单位为 GiB；available_gib 估计可供新进程使用的内存");
                base.put("memory", memory);
                LinkedHashMap<String, Object> disk = new LinkedHashMap<>();
                disk.put("path", "/");
                disk.put("index", 3);
                disk.put("available_gib", 0.000031);
                disk.put("used_percent", 50);
                disk.put("inode_used_percent", 10);
                disk.put("source", "dskTable");
                base.put("disks", new ArrayList<>(List.of(disk)));
                LinkedHashMap<String, Object> nic = new LinkedHashMap<>();
                nic.put("name", "eth0");
                nic.put("index", 2);
                nic.put("up", true);
                nic.put("rx_bytes_per_second", 50.0);
                nic.put("tx_bytes_per_second", 100.0);
                base.put("interfaces", new ArrayList<>(List.of(nic)));
            }
            case "docker" -> {
                base.put("docker_version", "24.0.7");
                base.put("container_count", 3);
                base.put("running_count", 2);
                LinkedHashMap<String, Object> container = new LinkedHashMap<>();
                container.put("name", "web");
                container.put("image", "nginx:1.25");
                container.put("state", "running");
                container.put("status", "Up 3 days");
                container.put("cpu_percent", "0.15%");
                container.put("memory_used_gib", 0.047);
                container.put("memory_limit_gib", 1.0);
                base.put("containers", new ArrayList<>(List.of(container)));
                base.put("truncated", false);
            }
            case "mysql" -> {
                base.put("version", "5.7.44");
                base.put("server_host", "example-mysql");
                base.put("endpoint", "192.0.2.20:3306");
                base.put("read_only", false);
                base.put("database_count", 1);
                base.put("table_count", 1);
                base.put("view_count", 0);
                base.put("databases", new ArrayList<>());
                base.put("tables", new ArrayList<>());
                base.put("tables_truncated", false);
                base.put("views", new ArrayList<>());
                base.put("views_truncated", false);
                LinkedHashMap<String, Object> status = new LinkedHashMap<>();
                status.put("Uptime", 123L);
                status.put("Threads_connected", 3L);
                base.put("status", status);
                base.put("max_connections", 151L);
                base.put("connection_usage_percent", 1.99);
                base.put("innodb_buffer_pool_data_gib", 0.5);
                base.put("innodb_buffer_pool_hit_percent", 99.0);
            }
            default -> throw new IllegalArgumentException(kind);
        }
        return base;
    }

    public static LinkedHashMap<String, Object> failure(String asset, String kind, String errorCode, String message) {
        LinkedHashMap<String, Object> base = new LinkedHashMap<>();
        base.put("asset", asset);
        base.put("kind", kind);
        base.put("ok", false);
        base.put("checked_at", Times.nowIso());
        base.put("error_code", errorCode);
        base.put("error", message);
        return base;
    }

    public record Run(TaskRuntime runtime, TaskExecution ctx) {
    }

    public Run newRun() {
        String taskId = "task-" + (++taskSequence);
        Instant now = Instant.now();
        TaskRuntime runtime = new TaskRuntime(taskId, "session-test", "question", now,
                now.plusSeconds(60), 500, mapper);
        runtime.markRunning(now);
        return new Run(runtime, new TaskExecution(runtime, toolCalls));
    }

    public String ask(String question, List<ChatMessage> history, Run run) {
        return agent.run(question, history, run.ctx);
    }

    public String ask(String question, Run run) {
        return ask(question, List.of(), run);
    }

    public static List<String> eventTypes(TaskRuntime runtime) {
        return runtime.eventsSnapshot().stream().map(event -> event.type()).toList();
    }

    @Override
    public void close() {
        probeExecutor.shutdownNow();
    }
}