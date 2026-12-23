package com.agentic.monitor.model;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * demo 模式脚本化假模型：完全离线、确定性，按问题与已返回的工具结果逐轮决定下一步。
 * 只提出工具调用请求（技能仍然先加载再检查），最终回答由本次实测工具结果动态拼装，
 * 不返回写死的最终报告；用量缺失时返回 UNKNOWN。
 */
public class ScriptedDemoModel {

    public static final String MODEL_NAME = "demo-scripted-model";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern CONTEXT_PREFIX = Pattern.compile("^当前选中资产[：:]\\s*([A-Za-z0-9_-]+)[。\\n]");

    private static final String SNMP_DIAGNOSIS = "snmp-diagnosis";
    private static final String MYSQL_DIAGNOSIS = "mysql-diagnosis";

    /** 明确的资产标识/特征别名优先；泛称（示例主机、Linux 主机（示例））仅在没有明确标识时使用。 */
    private static final String[][] EXPLICIT_ASSET_ALIASES = {
            {"example-fallback", "example-fallback"},
            {"example-slow", "example-slow"},
            {"example-linux", "example-linux"},
            {"分区回退", "example-fallback"},
            {"回退", "example-fallback"},
            {"慢速", "example-slow"},
            {"192.0.2.21", "example-fallback"},
            {"192.0.2.22", "example-slow"},
            {"192.0.2.20", "example-linux"},
    };

    private static final String[][] GENERIC_ASSET_ALIASES = {
            {"示例主机", "example-linux"},
            {"linux 主机（示例）", "example-linux"},
    };

    private final long delayMs;

    public ScriptedDemoModel(long delayMs) {
        this.delayMs = Math.max(0, delayMs);
    }

    public ModelReply complete(ModelRequest request) {
        sleep();
        List<ChatMessage> messages = request.messages();
        int lastUser = -1;
        for (int index = messages.size() - 1; index >= 0; index--) {
            if (messages.get(index) instanceof ChatMessage.UserMessage) {
                lastUser = index;
                break;
            }
        }
        if (lastUser < 0) {
            throw new ModelException("invalid_request", "缺少用户问题");
        }
        String question = ((ChatMessage.UserMessage) messages.get(lastUser)).content();

        // 收集本任务内已执行的工具调用及其结果（不在同一会话的旧轮次里找状态）。
        Map<String, ToolCall> callsById = new HashMap<>();
        List<ToolCall> orderedCalls = new ArrayList<>();
        Map<String, Map<String, Object>> resultsById = new HashMap<>();
        for (int index = lastUser + 1; index < messages.size(); index++) {
            ChatMessage message = messages.get(index);
            if (message instanceof ChatMessage.AssistantMessage assistant) {
                for (ToolCall call : assistant.toolCalls()) {
                    callsById.put(call.id(), call);
                    orderedCalls.add(call);
                }
            } else if (message instanceof ChatMessage.ToolMessage tool) {
                resultsById.put(tool.toolCallId(), parseJson(tool.content()));
            }
        }
        List<ExecutedCall> executed = new ArrayList<>();
        for (ToolCall call : orderedCalls) {
            Map<String, Object> result = resultsById.get(call.id());
            if (result != null) {
                executed.add(new ExecutedCall(call, result));
            }
        }

        ParsedQuestion parsed = parseQuestion(question);
        Plan plan = plan(parsed, executed);
        if (plan.nextTool != null) {
            boolean offered = request.tools().stream().anyMatch(tool -> tool.name().equals(plan.nextTool.name));
            if (!offered) {
                // 规划应当始终与技能快照一致；若不一致说明 demo 模型自身有缺陷，安全失败而不是绕过校验。
                throw new ModelException("demo_planner_error", "演示模型计划调用的工具不在本轮可用列表中");
            }
            String callId = "demo-call-" + (executed.size() + 1);
            ToolCall call = new ToolCall(callId, plan.nextTool.name, toJson(plan.nextTool.arguments));
            return new ModelReply(null, List.of(call), ModelUsage.UNKNOWN);
        }
        return new ModelReply(composeAnswer(parsed, executed), List.of(), ModelUsage.UNKNOWN);
    }

    // ------------------------------------------------------------------ 规划

    private record ParsedQuestion(String asset, String text) {
    }

    private record PlannedTool(String name, Map<String, Object> arguments) {
    }

    private record Plan(PlannedTool nextTool) {
        static Plan call(String name, Map<String, Object> arguments) {
            return new Plan(new PlannedTool(name, arguments));
        }

        static Plan finish() {
            return new Plan(null);
        }
    }

    private record ExecutedCall(ToolCall call, Map<String, Object> result) {
        String name() {
            return call.name();
        }

        boolean succeeded() {
            if (result.containsKey("error")) {
                return false;
            }
            Object ok = result.get("ok");
            return !(ok instanceof Boolean bool) || bool;
        }

        Map<String, Object> arguments() {
            return parseJson(call.arguments());
        }
    }

    private ParsedQuestion parseQuestion(String question) {
        String asset = null;
        String rest = question;
        Matcher matcher = CONTEXT_PREFIX.matcher(question);
        if (matcher.find()) {
            asset = matcher.group(1);
            rest = question.substring(matcher.end()).trim();
        }
        String lower = rest.toLowerCase(Locale.ROOT);
        if (asset == null) {
            asset = findAssetAlias(lower, EXPLICIT_ASSET_ALIASES);
        }
        if (asset == null) {
            asset = findAssetAlias(lower, GENERIC_ASSET_ALIASES);
        }
        if (asset == null) {
            asset = "example-linux";
        }
        return new ParsedQuestion(asset, rest);
    }

    private static String findAssetAlias(String lowerQuestion, String[][] aliases) {
        String found = null;
        int bestIndex = Integer.MAX_VALUE;
        for (String[] alias : aliases) {
            int index = lowerQuestion.indexOf(alias[0].toLowerCase(Locale.ROOT));
            if (index >= 0 && index < bestIndex) {
                bestIndex = index;
                found = alias[1];
            }
        }
        return found;
    }

    private Plan plan(ParsedQuestion parsed, List<ExecutedCall> executed) {
        String q = parsed.text().toLowerCase(Locale.ROOT);
        boolean wantsAll = containsAny(q, "综合", "全面", "整体", "全都", "所有");
        boolean history = containsAny(q, "历史", "对比", "趋势", "observation_history");
        boolean docker = wantsAll || containsAny(q, "docker", "容器", "container");
        boolean mysql = wantsAll || containsAny(q, "mysql", "数据库", "连接数", "连接情况", "连接占用",
                "慢查询", "innodb", "表", "视图", "库表");
        boolean snmp = wantsAll || containsAny(q, "cpu", "内存", "磁盘", "分区", "网卡", "snmp", "空间",
                "负载", "inode", "存储");
        boolean listAssets = containsAny(q, "哪些资产", "资产列表", "监控了哪些", "有哪些资产", "列出资产",
                "list_assets", "监控清单");
        if (!listAssets && !history && !docker && !mysql && !snmp
                && containsAny(q, "资产", "清单", "监控")) {
            listAssets = true;
        }
        if (!listAssets && !history && !docker && !mysql && !snmp) {
            snmp = true;
        }

        String asset = parsed.asset();
        if (listAssets) {
            if (!hasExecuted(executed, "list_assets")) {
                return Plan.call("list_assets", new LinkedHashMap<>());
            }
            return Plan.finish();
        }
        if (history) {
            if (!hasExecuted(executed, "observation_history")) {
                return Plan.call("observation_history", Map.of("asset", asset));
            }
            return Plan.finish();
        }

        boolean snmpLoaded = skillLoaded(executed, SNMP_DIAGNOSIS);
        boolean mysqlLoaded = skillLoaded(executed, MYSQL_DIAGNOSIS);

        if (snmp) {
            if (!hasExecuted(executed, "check_snmp")) {
                if (!snmpLoaded) {
                    return Plan.call("load_skill", Map.of("name", SNMP_DIAGNOSIS));
                }
                return Plan.call("check_snmp", Map.of("asset", asset));
            }
        }
        if (docker) {
            if (!hasExecuted(executed, "check_docker")) {
                return Plan.call("check_docker", Map.of("asset", asset));
            }
        }
        if (mysql) {
            if (!hasExecuted(executed, "check_mysql")) {
                if (!mysqlLoaded) {
                    return Plan.call("load_skill", Map.of("name", MYSQL_DIAGNOSIS));
                }
                return Plan.call("check_mysql", Map.of("asset", asset));
            }
        }
        return Plan.finish();
    }

    private static boolean hasExecuted(List<ExecutedCall> executed, String toolName) {
        return executed.stream().anyMatch(call -> call.name().equals(toolName));
    }

    private static boolean skillLoaded(List<ExecutedCall> executed, String skill) {
        for (ExecutedCall call : executed) {
            if (!call.name().equals("load_skill")) {
                continue;
            }
            Object name = call.arguments().get("name");
            if (skill.equals(name) && call.result().containsKey("instructions")) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ 回答拼装

    private String composeAnswer(ParsedQuestion parsed, List<ExecutedCall> executed) {
        List<String> sections = new ArrayList<>();
        String asset = parsed.asset();
        String display = asset;
        for (ExecutedCall call : executed) {
            switch (call.name()) {
                case "list_assets" -> sections.add(composeAssets(call.result()));
                case "check_snmp" -> sections.add(composeSnmp(call.result(), displayName(call.result(), asset)));
                case "check_docker" -> sections.add(composeDocker(call.result(), displayName(call.result(), asset)));
                case "check_mysql" -> sections.add(composeMysql(call.result(), displayName(call.result(), asset)));
                case "observation_history" ->
                        sections.add(composeHistory(call.result(), displayName(call.result(), asset)));
                default -> {
                    // load_skill 不进入最终答案
                }
            }
        }
        if (sections.isEmpty()) {
            return "本次没有取得可展示的观测结果。";
        }
        return String.join("\n\n", sections);
    }

    private static String displayName(Map<String, Object> result, String fallback) {
        Object display = result.get("display_name");
        return display == null ? fallback : String.valueOf(display);
    }

    private String composeAssets(Map<String, Object> result) {
        if (result.containsKey("error")) {
            return "### 资产清单\n- 查询失败：" + text(result.get("error"));
        }
        List<?> assets = asList(result.get("assets"));
        StringBuilder builder = new StringBuilder("### 资产清单\n");
        if (assets.isEmpty()) {
            builder.append("当前清单中没有已登记资产。");
            return builder.toString();
        }
        for (Object item : assets) {
            Map<String, Object> asset = asMap(item);
            List<?> services = asList(asset.get("services"));
            String serviceText = services.isEmpty() ? "无" : String.join("、", services.stream().map(String::valueOf).toList());
            builder.append("- **").append(get(asset, "display_name", text(asset.get("name"))))
                    .append("**（").append(text(asset.get("name"))).append("），类型 ")
                    .append(text(asset.get("kind"))).append("，主机 ").append(text(asset.get("host")))
                    .append("，可用服务：").append(serviceText);
            String description = textOrEmpty(asset.get("description"));
            if (!description.isEmpty()) {
                builder.append("；").append(description);
            }
            builder.append('\n');
        }
        return builder.toString().stripTrailing();
    }

    private String composeSnmp(Map<String, Object> result, String displayName) {
        StringBuilder builder = new StringBuilder();
        builder.append("### 主机 SNMP 巡检 · ").append(displayName).append('\n');
        builder.append("- 采样时间（checked_at）：").append(text(result.get("checked_at"))).append("（UTC）\n");
        if (!Boolean.TRUE.equals(result.get("ok"))) {
            builder.append("- 状态：采集失败（").append(get(result, "error_code", "probe_failed")).append("）\n");
            builder.append("- 失败原因：").append(get(result, "error", "原因未知")).append('\n');
            builder.append("- 说明：本次未能取得指标，只能确认采集失败，不能据此判断主机宕机。");
            return builder.toString().stripTrailing();
        }
        Map<String, Object> cpu = asMap(result.get("cpu"));
        Map<String, Object> memory = asMap(result.get("memory"));
        builder.append("- **实测 · CPU**：使用率 ").append(valueOrDash(cpu.get("utilization_percent"), "%"))
                .append("（空闲率 ").append(valueOrDash(cpu.get("idle_percent"), "%"))
                .append("，窗口：").append(get(cpu, "window", "—")).append("）\n");
        builder.append("- **实测 · 内存**：总量 ").append(get(memory, "total_size", "—"))
                .append("，可用 ").append(get(memory, "available_size", "—"))
                .append("（").append(valueOrDash(memory.get("available_percent"), "%"))
                .append("），空闲 ").append(get(memory, "free_size", "—"))
                .append("（").append(valueOrDash(memory.get("free_percent"), "%")).append("）\n");

        List<?> disks = asList(result.get("disks"));
        if (disks.isEmpty()) {
            builder.append("- **实测 · 分区**：未发现分区\n");
        } else {
            builder.append("- **实测 · 分区**：\n\n");
            builder.append("| 挂载点 | 剩余容量 | 已用率 | inode 使用率 | 来源 |\n|---|---|---|---|---|\n");
            for (Object item : disks) {
                Map<String, Object> disk = asMap(item);
                Object inode = disk.get("inode_used_percent");
                builder.append("| ").append(text(disk.get("path"))).append(" | ")
                        .append(get(disk, "available_size", "—")).append(" | ")
                        .append(valueOrDash(disk.get("used_percent"), "%")).append(" | ")
                        .append(inode == null ? "不可用" : valueOrDash(inode, "%")).append(" | ")
                        .append(text(disk.get("source"))).append(" |\n");
            }
        }
        List<?> interfaces = asList(result.get("interfaces"));
        if (!interfaces.isEmpty()) {
            builder.append("\n| 网卡 | 在线 | 接收 (B/s) | 发送 (B/s) |\n|---|---|---|---|\n");
            for (Object item : interfaces) {
                Map<String, Object> nic = asMap(item);
                builder.append("| ").append(text(nic.get("name"))).append(" | ")
                        .append(Boolean.TRUE.equals(nic.get("up")) ? "是" : "否").append(" | ")
                        .append(valueOrDash(nic.get("rx_bytes_per_second"), "")).append(" | ")
                        .append(valueOrDash(nic.get("tx_bytes_per_second"), "")).append(" |\n");
            }
        }
        builder.append('\n');
        builder.append("- **判断**：").append(snmpJudgement(cpu, memory, disks, interfaces)).append('\n');
        List<String> notes = new ArrayList<>();
        for (Object warning : asList(result.get("warnings"))) {
            notes.add(String.valueOf(warning));
        }
        if (cpu.get("utilization_percent") == null) {
            notes.add("CPU 使用率缺失");
        }
        if (memory.get("available_percent") == null) {
            notes.add("可用内存缺失");
        }
        if (!notes.isEmpty()) {
            builder.append("- **缺失指标与注意事项**：").append(String.join("；", notes)).append('\n');
        }
        return builder.toString().stripTrailing();
    }

    private String snmpJudgement(Map<String, Object> cpu, Map<String, Object> memory,
                                 List<?> disks, List<?> interfaces) {
        List<String> judgements = new ArrayList<>();
        Double utilization = asDouble(cpu.get("utilization_percent"));
        if (utilization != null) {
            judgements.add(utilization >= 80 ? "CPU 使用率偏高（" + trimNumber(utilization) + "%）"
                    : "CPU 使用率处于正常水平（" + trimNumber(utilization) + "%）");
        } else {
            judgements.add("CPU 使用率缺失，无法判断");
        }
        Double availablePercent = asDouble(memory.get("available_percent"));
        if (availablePercent != null) {
            if (availablePercent < 20) {
                judgements.add("可用内存偏低（" + trimNumber(availablePercent) + "%）");
            } else if (availablePercent >= 50) {
                judgements.add("可用内存充足（" + trimNumber(availablePercent) + "%）");
            } else {
                judgements.add("可用内存一般（" + trimNumber(availablePercent) + "%）");
            }
        } else {
            judgements.add("可用内存缺失，无法判断");
        }
        for (Object item : disks) {
            Map<String, Object> disk = asMap(item);
            Double used = asDouble(disk.get("used_percent"));
            if (used != null && used >= 85) {
                judgements.add("分区 " + text(disk.get("path")) + " 使用率偏高（" + trimNumber(used) + "%）");
            }
            if ("hrStorage".equals(disk.get("source"))) {
                judgements.add("分区来自 hrStorage 回退，inode 使用率不可用，也不能声称覆盖所有磁盘");
                break;
            }
        }
        for (Object item : interfaces) {
            Map<String, Object> nic = asMap(item);
            if (!Boolean.TRUE.equals(nic.get("up"))) {
                judgements.add("网卡 " + text(nic.get("name")) + " 当前非在线状态");
            }
        }
        return String.join("；", judgements) + "。";
    }

    private String composeDocker(Map<String, Object> result, String displayName) {
        StringBuilder builder = new StringBuilder();
        builder.append("### Docker · ").append(displayName).append('\n');
        builder.append("- 采样时间（checked_at）：").append(text(result.get("checked_at"))).append("（UTC）\n");
        if (!Boolean.TRUE.equals(result.get("ok"))) {
            builder.append("- 状态：采集失败（").append(get(result, "error_code", "probe_failed")).append("）\n");
            builder.append("- 失败原因：").append(get(result, "error", "原因未知")).append('\n');
            builder.append("- 说明：Docker 采集失败不能据此判断主机宕机，也不代表 Docker 服务必然停止运行。");
            return builder.toString().stripTrailing();
        }
        long total = asLong(result.get("container_count"), 0);
        long running = asLong(result.get("running_count"), 0);
        builder.append("- **实测 · 版本与容器**：Docker 版本 ").append(get(result, "docker_version", "—"))
                .append("，容器总数 ").append(total).append("，运行中 ").append(running).append('\n');
        List<?> containers = asList(result.get("containers"));
        if (containers.isEmpty()) {
            builder.append("- **实测 · 容器明细**：本次查询没有发现容器。\n");
        } else {
            builder.append("- **实测 · 容器明细**：\n\n");
            builder.append("| 容器 | 镜像 | 状态 | CPU | 内存 | 内存上限 | PIDs |\n|---|---|---|---|---|---|---|\n");
            for (Object item : containers) {
                Map<String, Object> container = asMap(item);
                builder.append("| ").append(text(container.get("name"))).append(" | ")
                        .append(text(container.get("image"))).append(" | ")
                        .append(get(container, "status", text(container.get("state")))).append(" | ")
                        .append(get(container, "cpu_percent", "—")).append(" | ")
                        .append(get(container, "memory_used_size", "—")).append(" | ")
                        .append(get(container, "memory_limit_size", "—")).append(" | ")
                        .append(get(container, "pids", "—")).append(" |\n");
            }
            if (Boolean.TRUE.equals(result.get("truncated"))) {
                builder.append("\n容器明细只展示前 50 个，以上数量为完整统计。\n");
            }
        }
        builder.append('\n');
        if (running < total) {
            builder.append("- **判断**：有 ").append(total - running)
                    .append(" 个容器未处于运行状态，建议查看对应容器的状态说明。\n");
        } else {
            builder.append("- **判断**：已发现的容器均处于运行状态。\n");
        }
        builder.append("- **说明**：容器 CPU/内存为 `docker stats --no-stream` 单次采样值，内存上限已按十进制 MB/GB 展示。");
        return builder.toString().stripTrailing();
    }

    private String composeMysql(Map<String, Object> result, String displayName) {
        StringBuilder builder = new StringBuilder();
        builder.append("### MySQL · ").append(displayName).append('\n');
        builder.append("- 采样时间（checked_at）：").append(text(result.get("checked_at"))).append("（UTC）\n");
        if (!Boolean.TRUE.equals(result.get("ok"))) {
            builder.append("- 状态：采集失败（").append(get(result, "error_code", "probe_failed")).append("）\n");
            builder.append("- 失败原因：").append(get(result, "error", "原因未知")).append('\n');
            builder.append("- 说明：本次 MySQL 采集失败，只能确认未取得指标，不能据此判断 MySQL 宕机。");
            return builder.toString().stripTrailing();
        }
        Map<String, Object> status = asMap(result.get("status"));
        builder.append("- **实测 · 实例**：版本 ").append(get(result, "version", "—"))
                .append("，端点 ").append(get(result, "endpoint", "—"))
                .append("，server_host ").append(get(result, "server_host", "—"))
                .append("，read_only ").append(String.valueOf(result.get("read_only"))).append('\n');
        builder.append("- **实测 · 连接**：当前连接 ").append(get(status, "Threads_connected", "—"))
                .append(" / 最大连接 ").append(get(result, "max_connections", "—"))
                .append("，连接占用率 ").append(valueOrDash(result.get("connection_usage_percent"), "%"))
                .append("，运行线程 ").append(get(status, "Threads_running", "—"))
                .append("，运行时间 ").append(get(status, "Uptime", "—")).append(" 秒\n");
        builder.append("- **实测 · 查询与 InnoDB**：累计请求 ").append(get(status, "Questions", "—"))
                .append("，累计慢查询 ").append(get(status, "Slow_queries", "—"))
                .append("，缓冲池数据 ").append(get(result, "innodb_buffer_pool_data_size", "—"))
                .append("，缓冲池命中率 ").append(valueOrDash(result.get("innodb_buffer_pool_hit_percent"), "%"))
                .append("（读请求 ").append(get(status, "Innodb_buffer_pool_read_requests", "—"))
                .append("，物理读 ").append(get(status, "Innodb_buffer_pool_reads", "—")).append("）\n");

        if (result.get("metadata_error") != null) {
            builder.append("- **元数据**：数据库与表信息查询失败（").append(text(result.get("metadata_error")))
                    .append("）；实例状态仍可用，空结果不代表业务库为空。\n");
        } else if (result.containsKey("database_count")) {
            builder.append("- **实测 · 业务库汇总**：业务库 ").append(text(result.get("database_count")))
                    .append(" 个，表 ").append(text(result.get("table_count")))
                    .append(" 个，视图 ").append(text(result.get("view_count"))).append(" 个\n");
            List<?> databases = asList(result.get("databases"));
            if (databases.isEmpty()) {
                builder.append("- 当前监控账号未发现可见的业务数据库。\n");
            } else {
                builder.append("\n| 数据库 | 表数 | 视图数 | 估算行数 | 数据 | 索引 | 合计 |\n|---|---|---|---|---|---|---|\n");
                for (Object item : databases) {
                    Map<String, Object> db = asMap(item);
                    builder.append("| ").append(text(db.get("name"))).append(" | ")
                            .append(text(db.get("table_count"))).append(" | ")
                            .append(text(db.get("view_count"))).append(" | ")
                            .append(text(db.get("estimated_rows"))).append(" | ")
                            .append(get(db, "data_size", "—")).append(" | ")
                            .append(get(db, "index_size", "—")).append(" | ")
                            .append(get(db, "total_size", "—")).append(" |\n");
                }
                builder.append('\n');
            }
            List<?> tables = asList(result.get("tables"));
            if (!tables.isEmpty()) {
                builder.append("| 表 | 数据库 | 引擎 | 估算行数 | 数据 | 索引 | 合计 |\n|---|---|---|---|---|---|---|\n");
                for (Object item : tables) {
                    Map<String, Object> table = asMap(item);
                    builder.append("| ").append(text(table.get("name"))).append(" | ")
                            .append(text(table.get("database"))).append(" | ")
                            .append(get(table, "engine", "—")).append(" | ")
                            .append(get(table, "estimated_rows", "—")).append(" | ")
                            .append(get(table, "data_size", "—")).append(" | ")
                            .append(get(table, "index_size", "—")).append(" | ")
                            .append(get(table, "total_size", "—")).append(" |\n");
                }
                builder.append('\n');
            }
            List<?> views = asList(result.get("views"));
            if (!views.isEmpty()) {
                List<String> names = new ArrayList<>();
                for (Object item : views) {
                    Map<String, Object> view = asMap(item);
                    names.add(text(view.get("database")) + "." + text(view.get("name")));
                }
                builder.append("- 视图：").append(String.join("、", names)).append('\n');
            }
            if (Boolean.TRUE.equals(result.get("tables_truncated")) || Boolean.TRUE.equals(result.get("views_truncated"))) {
                builder.append("- 表或视图明细仅展示前 50 项，上方数量为完整统计。\n");
            }
        }
        builder.append('\n');
        builder.append("- **判断**：").append(mysqlJudgement(result, status)).append('\n');
        builder.append("- **说明**：Questions、Slow_queries 等为累计值而非每秒速率；estimated_rows 与库表空间为估算值；容量按十进制 MB/GB 展示。");
        return builder.toString().stripTrailing();
    }

    private String mysqlJudgement(Map<String, Object> result, Map<String, Object> status) {
        List<String> judgements = new ArrayList<>();
        Double usage = asDouble(result.get("connection_usage_percent"));
        if (usage == null) {
            judgements.add("连接占用率无法计算（缺少 Threads_connected 或 max_connections 为 0）");
        } else if (usage >= 80) {
            judgements.add("连接占用率较高（" + trimNumber(usage) + "%，" + text(status.get("Threads_connected"))
                    + "/" + text(result.get("max_connections")) + "），接近最大连接数上限，建议排查连接池或长连接占用");
        } else if (usage >= 60) {
            judgements.add("连接占用率偏高（" + trimNumber(usage) + "%），建议持续关注");
        } else {
            judgements.add("连接占用率正常（" + trimNumber(usage) + "%）");
        }
        Double hit = asDouble(result.get("innodb_buffer_pool_hit_percent"));
        if (hit == null) {
            judgements.add("缓冲池命中率缺失，无法判断");
        } else if (hit < 95) {
            judgements.add("InnoDB 缓冲池命中率偏低（" + trimNumber(hit) + "%），可能存在较多物理读");
        } else {
            judgements.add("InnoDB 缓冲池命中率良好（" + trimNumber(hit) + "%）");
        }
        if (result.get("metadata_error") != null) {
            judgements.add("元数据查询失败，无法判断业务库与表的情况");
        }
        return String.join("；", judgements) + "。";
    }

    private String composeHistory(Map<String, Object> result, String displayName) {
        StringBuilder builder = new StringBuilder();
        builder.append("### 历史观测 · ").append(displayName).append('\n');
        if (result.containsKey("error")) {
            builder.append("- 查询失败：").append(text(result.get("error")));
            return builder.toString();
        }
        builder.append("- **说明**：以下为已保存的历史记录（historical=true），仅用于比较，不能代替本次实时查询。\n");
        List<?> observations = asList(result.get("observations"));
        if (observations.isEmpty()) {
            builder.append("- 暂无历史观测记录。");
            return builder.toString();
        }
        int index = 1;
        for (Object item : observations) {
            Map<String, Object> observation = asMap(item);
            builder.append(index++).append(". ").append(get(observation, "checked_at", "未知时间"))
                    .append(" UTC · ").append(text(observation.get("kind")))
                    .append(" · ").append(Boolean.TRUE.equals(observation.get("ok")) ? "成功" : "失败");
            if (!Boolean.TRUE.equals(observation.get("ok"))) {
                builder.append("（").append(get(observation, "error_code", get(observation, "error", "原因未知")))
                        .append("）");
            } else {
                String brief = briefObservation(observation);
                if (!brief.isEmpty()) {
                    builder.append(" · ").append(brief);
                }
            }
            builder.append('\n');
        }
        return builder.toString().stripTrailing();
    }

    private String briefObservation(Map<String, Object> observation) {
        String kind = text(observation.get("kind"));
        if ("snmp_v2c".equals(kind)) {
            Map<String, Object> cpu = asMap(observation.get("cpu"));
            Map<String, Object> memory = asMap(observation.get("memory"));
            return "CPU 使用率 " + valueOrDash(cpu.get("utilization_percent"), "%")
                    + "，可用内存 " + get(memory, "available_size", "—");
        }
        if ("docker".equals(kind)) {
            return "Docker " + get(observation, "docker_version", "—")
                    + "，运行中 " + get(observation, "running_count", "—") + "/"
                    + get(observation, "container_count", "—");
        }
        if ("mysql".equals(kind)) {
            return "MySQL " + get(observation, "version", "—")
                    + "，连接占用率 " + valueOrDash(observation.get("connection_usage_percent"), "%");
        }
        return "";
    }

    // ------------------------------------------------------------------ 工具方法

    private void sleep() {
        if (delayMs <= 0) {
            return;
        }
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ModelException("interrupted", "模型调用被中断");
        }
    }

    private static boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> parseJson(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> map = MAPPER.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {
            });
            return map == null ? new LinkedHashMap<>() : map;
        } catch (Exception ex) {
            return new LinkedHashMap<>();
        }
    }

    private static String toJson(Map<String, Object> value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception ex) {
            return "{}";
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private static List<?> asList(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private static String text(Object value) {
        return value == null ? "—" : String.valueOf(value);
    }

    private static String text(Object value, String fallback) {
        return value == null ? fallback : String.valueOf(value);
    }

    private static String get(Map<String, Object> map, String key, String fallback) {
        Object value = map.get(key);
        return value == null ? fallback : String.valueOf(value);
    }

    private static String textOrEmpty(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String valueOrDash(Object value, String suffix) {
        if (value == null) {
            return "—";
        }
        return trimNumber(value) + suffix;
    }

    private static String trimNumber(Object value) {
        if (value instanceof Number number) {
            double d = number.doubleValue();
            if (d == Math.rint(d)) {
                return String.valueOf((long) d);
            }
            return String.valueOf(d);
        }
        return String.valueOf(value);
    }

    private static Double asDouble(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static long asLong(Object value, long fallback) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value != null) {
            try {
                return Long.parseLong(String.valueOf(value));
            } catch (NumberFormatException ignored) {
                // fallthrough
            }
        }
        return fallback;
    }
}