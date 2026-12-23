package com.agentic.monitor.agent;

import com.agentic.monitor.inventory.AssetConfig;
import com.agentic.monitor.inventory.AssetRegistry;
import com.agentic.monitor.inventory.InventoryException;
import com.agentic.monitor.model.ToolCall;
import com.agentic.monitor.model.ToolSpec;
import com.agentic.monitor.observation.ObservationRepository;
import com.agentic.monitor.observation.StoredObservation;
import com.agentic.monitor.probe.ProbeKind;
import com.agentic.monitor.probe.ProbeOutcome;
import com.agentic.monitor.probe.ProbeService;
import com.agentic.monitor.skill.SkillRegistry;
import com.agentic.monitor.task.TaskEvent;
import com.agentic.monitor.task.TaskExecution;
import com.agentic.monitor.units.CapacityFormatter;
import com.agentic.monitor.util.Sanitizer;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 工具校验与执行器：严格校验工具名、JSON 参数（类型/额外字段）、技能前置条件与资产，
 * 再调用固定探针或读取观测历史；同一任务的同一 callId 只执行和记录一次。
 */
@Component
public class ToolExecutor {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final ToolRegistry toolRegistry;
    private final SkillRegistry skillRegistry;
    private final AssetRegistry assetRegistry;
    private final ProbeService probeService;
    private final ObservationRepository observationRepository;
    private final ObjectMapper objectMapper;

    public ToolExecutor(ToolRegistry toolRegistry, SkillRegistry skillRegistry, AssetRegistry assetRegistry,
                        ProbeService probeService, ObservationRepository observationRepository,
                        ObjectMapper objectMapper) {
        this.toolRegistry = toolRegistry;
        this.skillRegistry = skillRegistry;
        this.assetRegistry = assetRegistry;
        this.probeService = probeService;
        this.observationRepository = observationRepository;
        this.objectMapper = objectMapper;
    }

    /**
     * 执行一次模型请求的工具调用。
     *
     * @param skillSnapshot 本轮模型调用开始前的已加载技能快照（同时控制可见工具与服务端执行权限）
     */
    public ToolExecution execute(ToolCall call, Set<String> skillSnapshot, TaskExecution ctx, int round) {
        if (call.id() != null) {
            ToolExecution cached = ctx.cachedOutcome(call.id());
            if (cached != null) {
                // 同一任务内重复的 callId：不重复执行、不重复记录、不重复推送事件。
                return cached.asCached();
            }
        }
        Map<String, Object> argsHint = tryParseArguments(call.arguments());
        String displayHint = displayHint(argsHint);
        LinkedHashMap<String, Object> startedDetail = new LinkedHashMap<>();
        startedDetail.put("tool", call.name());
        startedDetail.put("call_id", call.id());
        startedDetail.put("round", round);
        String targetHint = "";
        if (displayHint != null) {
            startedDetail.put("display_name", displayHint);
            targetHint = "（" + displayHint + "）";
        } else if (argsHint.get("name") instanceof String skillName) {
            startedDetail.put("skill", skillName);
            targetHint = "（" + skillName + "）";
        }
        if (argsHint.get("asset") instanceof String assetRef) {
            startedDetail.put("asset", assetRef);
        }
        ctx.publish(TaskEvent.TOOL_STARTED, "开始调用 " + call.name() + targetHint, startedDetail);

        Instant startedAt = Instant.now();
        long startNanos = System.nanoTime();
        ToolExecution outcome;
        try {
            outcome = dispatch(call, skillSnapshot, ctx, round);
        } catch (ToolErrorException ex) {
            outcome = failure(call, ex.errorCode, ex.getMessage(), argsHint);
        } catch (RuntimeException ex) {
            // 原始异常可能包含连接信息，只返回安全错误。
            outcome = failure(call, "tool_failed", "工具执行失败", argsHint);
        }
        long durationMs = Math.max(0, (System.nanoTime() - startNanos) / 1_000_000);
        outcome = outcome.withDuration(durationMs);

        if (ctx.isCancelled() && "cancelled".equals(outcome.errorCode())) {
            // 任务已取消/超时：不再推送事件和写入记录，由 Agent 负责终止。
            ctx.rememberOutcome(call.id(), outcome);
            return outcome;
        }

        LinkedHashMap<String, Object> detail = new LinkedHashMap<>();
        detail.put("tool", call.name());
        detail.put("call_id", call.id());
        detail.put("round", round);
        detail.put("ok", outcome.ok());
        detail.put("duration_ms", durationMs);
        if (outcome.asset() != null) {
            detail.put("asset", outcome.asset());
        }
        if (outcome.displayName() != null) {
            detail.put("display_name", outcome.displayName());
        }
        if (outcome.checkedAt() != null) {
            detail.put("checked_at", outcome.checkedAt());
        }
        if (outcome.observationId() != null) {
            detail.put("observation_id", outcome.observationId());
        }
        String summary;
        if (outcome.ok()) {
            String result = outcome.resultSummary() == null || outcome.resultSummary().isBlank()
                    ? "" : "：" + outcome.resultSummary();
            summary = call.name() + " 完成" + result + "（" + durationMs + " ms）";
        } else {
            detail.put("error_code", outcome.errorCode() == null ? "tool_failed" : outcome.errorCode());
            detail.put("error", outcome.errorMessage());
            summary = call.name() + " 失败：" + (outcome.resultSummary() == null || outcome.resultSummary().isBlank()
                    ? Sanitizer.truncate(outcome.errorMessage(), 120) : outcome.resultSummary());
        }
        ctx.publish(outcome.ok() ? TaskEvent.TOOL_COMPLETED : TaskEvent.TOOL_FAILED, summary, detail);
        ctx.rememberOutcome(call.id(), outcome);
        ctx.recordToolCall(round, call.id(), call.name(), outcome.asset(), outcome.displayName(),
                startedAt, durationMs, outcome);
        return outcome;
    }

    // ------------------------------------------------------------------ 校验与分发

    private ToolExecution dispatch(ToolCall call, Set<String> skillSnapshot, TaskExecution ctx, int round) {
        String name = call.name();
        ToolSpec spec = toolRegistry.find(name)
                .orElseThrow(() -> new ToolErrorException("unknown_tool", "未知工具: " + name));
        Map<String, Object> args = parseAndValidate(spec, call.arguments());
        if (spec.requiresSkill() && !skillSnapshot.contains(spec.requiredSkill())) {
            throw new ToolErrorException("skill_required",
                    "请先调用 load_skill 读取 " + spec.requiredSkill() + "，下一轮再调用 " + name);
        }
        return switch (name) {
            case ToolRegistry.LIST_ASSETS -> handleListAssets(call);
            case ToolRegistry.LOAD_SKILL -> handleLoadSkill(call, (String) args.get("name"), ctx, round);
            case ToolRegistry.CHECK_SNMP -> handleProbe(call, ctx, (String) args.get("asset"), ProbeKind.SNMP);
            case ToolRegistry.CHECK_DOCKER -> handleProbe(call, ctx, (String) args.get("asset"), ProbeKind.DOCKER);
            case ToolRegistry.CHECK_MYSQL -> handleProbe(call, ctx, (String) args.get("asset"), ProbeKind.MYSQL);
            case ToolRegistry.OBSERVATION_HISTORY -> handleHistory(call, (String) args.get("asset"));
            default -> throw new ToolErrorException("unknown_tool", "未知工具: " + name);
        };
    }

    private Map<String, Object> parseAndValidate(ToolSpec spec, String rawArguments) {
        String text = rawArguments == null || rawArguments.isBlank() ? "{}" : rawArguments;
        Object parsed;
        try {
            parsed = objectMapper.readValue(text, Object.class);
        } catch (Exception ex) {
            throw new ToolErrorException("invalid_arguments", "工具参数不是合法 JSON");
        }
        if (!(parsed instanceof Map<?, ?> rawMap)) {
            throw new ToolErrorException("invalid_arguments", "工具参数必须是对象");
        }
        List<String> allowed = allowedFields(spec.name());
        for (Object key : rawMap.keySet()) {
            if (!allowed.contains(String.valueOf(key))) {
                throw new ToolErrorException("invalid_arguments", "工具参数包含不支持的字段: " + key);
            }
        }
        Map<String, Object> args = new LinkedHashMap<>();
        for (String field : allowed) {
            if (!rawMap.containsKey(field)) {
                throw new ToolErrorException("invalid_arguments", "缺少必需参数: " + field);
            }
            Object value = rawMap.get(field);
            if (!(value instanceof String stringValue)) {
                throw new ToolErrorException("invalid_arguments", "工具参数 " + field + " 必须是字符串");
            }
            args.put(field, stringValue);
        }
        return args;
    }

    private static List<String> allowedFields(String toolName) {
        return switch (toolName) {
            case ToolRegistry.LIST_ASSETS -> List.of();
            case ToolRegistry.LOAD_SKILL -> List.of("name");
            default -> List.of("asset");
        };
    }

    // ------------------------------------------------------------------ 工具实现

    private ToolExecution handleListAssets(ToolCall call) {
        Map<String, Object> value = assetRegistry.publicList();
        String content = json(CapacityFormatter.publicUnits(value));
        List<?> assets = (List<?>) value.get("assets");
        return new ToolExecution(true, null, null, content, null, null, null, null, null, null,
                "共 " + assets.size() + " 个资产", 0, false);
    }

    private ToolExecution handleLoadSkill(ToolCall call, String name, TaskExecution ctx, int round) {
        String instructions = skillRegistry.find(name)
                .orElseThrow(() -> new ToolErrorException("unknown_skill", "未知技能"));
        LinkedHashMap<String, Object> value = new LinkedHashMap<>();
        value.put("name", name);
        value.put("instructions", instructions);
        LinkedHashMap<String, Object> detail = new LinkedHashMap<>();
        detail.put("skill", name);
        detail.put("round", round);
        ctx.publish(TaskEvent.SKILL_LOADED, "已加载技能 " + name, detail);
        return new ToolExecution(true, null, null, json(value), null, null, null, null, null, name,
                "已加载技能 " + name, 0, false);
    }

    private ToolExecution handleProbe(ToolCall call, TaskExecution ctx, String reference, ProbeKind kind) {
        ProbeOutcome probe = probeService.run(reference, kind, "AGENT", ctx.taskId(),
                ctx::isCancelled, ctx.deadline());
        LinkedHashMap<String, Object> observation = new LinkedHashMap<>();
        if (probe.observation() != null) {
            observation.putAll(probe.observation());
        }
        String canonical = observation.get("asset") instanceof String asset ? asset : reference;
        String displayName = null;
        if (assetRegistry.contains(canonical)) {
            AssetConfig asset = assetRegistry.get(canonical);
            displayName = asset.displayName();
            observation.put("display_name", displayName);
        }
        Object converted = CapacityFormatter.publicUnits(observation);
        String modelContent = json(converted);
        boolean ok = Boolean.TRUE.equals(observation.get("ok"));
        String errorCode = str(observation.get("error_code"));
        String error = str(observation.get("error"));
        String checkedAt = str(observation.get("checked_at"));
        String obsKind = str(observation.get("kind"));
        if (probe.recorded()) {
            LinkedHashMap<String, Object> ref = new LinkedHashMap<>();
            ref.put("asset", canonical);
            if (displayName != null) {
                ref.put("display_name", displayName);
            }
            ref.put("kind", obsKind);
            ref.put("checked_at", checkedAt);
            ref.put("ok", ok);
            if (!ok && errorCode != null) {
                ref.put("error_code", errorCode);
            }
            if (probe.observationId() != null) {
                ref.put("observation_id", probe.observationId());
            }
            ctx.addObservationRef(ref);
        }
        String summary;
        if (ok) {
            summary = okSummary(kind, converted);
        } else {
            String code = errorCode == null ? "probe_failed" : errorCode;
            summary = code + (error != null ? "：" + Sanitizer.truncate(error, 120) : "");
        }
        return new ToolExecution(ok, ok ? null : (errorCode == null ? "probe_failed" : errorCode),
                ok ? null : error, modelContent, canonical, displayName, checkedAt, obsKind,
                probe.observationId(), null, summary, 0, false);
    }

    private ToolExecution handleHistory(ToolCall call, String reference) {
        String asset;
        try {
            asset = assetRegistry.resolve(reference);
        } catch (InventoryException ex) {
            throw new ToolErrorException(ex.getErrorCode(), ex.getMessage());
        }
        AssetConfig config = assetRegistry.get(asset);
        List<StoredObservation> recent = observationRepository.historyForTool(asset);
        List<Object> observations = new ArrayList<>();
        for (StoredObservation observation : recent) {
            observations.add(observation.data());
        }
        LinkedHashMap<String, Object> value = new LinkedHashMap<>();
        value.put("asset", asset);
        value.put("display_name", config.displayName());
        value.put("historical", true);
        value.put("observations", observations);
        Object converted = CapacityFormatter.publicUnits(value);
        return new ToolExecution(true, null, null, json(converted), asset, config.displayName(), null, null,
                null, null, "返回 " + observations.size() + " 条历史观测（historical=true，仅供参考）", 0, false);
    }

    private String okSummary(ProbeKind kind, Object converted) {
        Map<String, Object> map = converted instanceof Map<?, ?> raw ? castMap(raw) : Map.of();
        switch (kind) {
            case SNMP -> {
                List<String> parts = new ArrayList<>();
                Map<String, Object> cpu = child(map, "cpu");
                if (cpu.get("utilization_percent") != null) {
                    parts.add("CPU 使用率 " + trimNumber(cpu.get("utilization_percent")) + "%");
                }
                Map<String, Object> memory = child(map, "memory");
                if (memory.get("available_size") != null) {
                    parts.add("可用内存 " + memory.get("available_size"));
                }
                return parts.isEmpty() ? "SNMP 巡检完成" : String.join("，", parts);
            }
            case DOCKER -> {
                return "Docker " + text(map.get("docker_version")) + "，运行中 "
                        + text(map.get("running_count")) + "/" + text(map.get("container_count")) + " 个容器";
            }
            case MYSQL -> {
                String base = "MySQL " + text(map.get("version"));
                Object usage = map.get("connection_usage_percent");
                return usage == null ? base : base + "，连接占用率 " + trimNumber(usage) + "%";
            }
            default -> {
                return "完成";
            }
        }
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

    private static Map<String, Object> child(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value instanceof Map<?, ?> raw ? castMap(raw) : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> raw) {
        return (Map<String, Object>) raw;
    }

    private static String text(Object value) {
        return value == null ? "—" : String.valueOf(value);
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private ToolExecution failure(ToolCall call, String code, String message, Map<String, Object> argsHint) {
        String asset = argsHint.get("asset") instanceof String value ? value : null;
        LinkedHashMap<String, Object> error = new LinkedHashMap<>();
        error.put("error", message);
        return new ToolExecution(false, code, message, json(error), asset, null, null, null, null, null,
                code, 0, false);
    }

    private String displayHint(Map<String, Object> argsHint) {
        Object assetRef = argsHint.get("asset");
        if (assetRef instanceof String reference) {
            try {
                String canonical = assetRegistry.resolve(reference);
                return assetRegistry.get(canonical).displayName();
            } catch (InventoryException ex) {
                return null;
            }
        }
        return null;
    }

    private Map<String, Object> tryParseArguments(String rawArguments) {
        String text = rawArguments == null || rawArguments.isBlank() ? "{}" : rawArguments;
        try {
            Object parsed = objectMapper.readValue(text, Object.class);
            if (parsed instanceof Map<?, ?> map) {
                LinkedHashMap<String, Object> result = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    result.put(String.valueOf(entry.getKey()), entry.getValue());
                }
                return result;
            }
        } catch (Exception ignored) {
            // 参数非法时由正式校验给出可纠正错误
        }
        return new LinkedHashMap<>();
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("无法序列化工具结果");
        }
    }

    /** 内部工具错误：返回给模型的可纠正错误。 */
    private static final class ToolErrorException extends RuntimeException {
        private final String errorCode;

        private ToolErrorException(String errorCode, String message) {
            super(message);
            this.errorCode = errorCode;
        }
    }
}