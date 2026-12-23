package com.agentic.monitor.agent;

import com.agentic.monitor.inventory.AssetConfig;
import com.agentic.monitor.inventory.AssetRegistry;
import com.agentic.monitor.model.ChatMessage;
import com.agentic.monitor.model.ModelClient;
import com.agentic.monitor.model.ToolCall;
import com.agentic.monitor.model.ToolSpec;
import com.agentic.monitor.task.TaskExecution;
import com.agentic.monitor.units.CapacityFormatter;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.tool.ToolkitConfig;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AgentScope 驱动的诊断 Agent：每个问题创建一个独立的 {@link ReActAgent}（独立上下文、
 * 技能集合与轮次预算）并只发起一次 Agent 调用；多轮模型决策与工具执行由 AgentScope 推进：
 * {@code ReActAgent → Toolkit → ToolExecutor → ProbeService}。
 *
 * <p>六个业务工具以 {@link AgentTool} 适配器注册到 {@link Toolkit}，调用统一进入
 * {@link ToolExecutor}（沿用参数验证、技能快照、重复 callId 去重、事件发布与审计）。
 * 模型调用边界（单轮超时、并发上限、轮次与 Token 统计、技能快照工具过滤、拦截自动总结）
 * 由 {@link ModelInvoker} 提供的中间件负责；任务总超时、取消与终态仍由任务服务管理。</p>
 */
@Component
public class DiagnosticAgent {

    public static final int MAX_ROUNDS = 6;

    private final ToolRegistry toolRegistry;
    private final ToolExecutor toolExecutor;
    private final ModelInvoker modelInvoker;
    private final AssetRegistry assetRegistry;
    private final ModelClient modelClient;
    private final ObjectMapper objectMapper;

    public DiagnosticAgent(ToolRegistry toolRegistry, ToolExecutor toolExecutor, ModelInvoker modelInvoker,
                           AssetRegistry assetRegistry, ModelClient modelClient, ObjectMapper objectMapper) {
        this.toolRegistry = toolRegistry;
        this.toolExecutor = toolExecutor;
        this.modelInvoker = modelInvoker;
        this.assetRegistry = assetRegistry;
        this.modelClient = modelClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 运行一个问题的诊断流程并返回最终回答。
     *
     * @param question       用户问题（可包含前端传入的选中资产上下文）
     * @param sessionHistory 会话历史问答（有界；不含技能授权与实时观测）
     * @param ctx            任务执行上下文
     */
    public String run(String question, List<ChatMessage> sessionHistory, TaskExecution ctx) {
        ctx.ensureActive();
        AgentTaskState state = new AgentTaskState();
        Toolkit toolkit = buildToolkit(ctx, state);
        MiddlewareBase modelMiddleware = modelInvoker.createTaskMiddleware(ctx, state, toolRegistry);

        ReActAgent agent = ReActAgent.builder()
                .name("agentic-monitor")
                .sysPrompt(toolRegistry.systemPrompt())
                .model(ModelInvoker.wrapModel(modelClient.model()))
                .toolkit(toolkit)
                .maxIters(MAX_ROUNDS)
                // 关闭框架级重试，避免额外模型请求；超时与失败由中间件和任务服务处理
                .maxRetries(1)
                .middleware(modelMiddleware)
                .build();

        List<Msg> input = new ArrayList<>();
        if (sessionHistory != null) {
            for (ChatMessage message : sessionHistory) {
                Msg converted = toMsg(message);
                if (converted != null) {
                    input.add(converted);
                }
            }
        }
        input.add(Msg.builder().name("user").role(MsgRole.USER).textContent(question).build());

        RuntimeContext runtimeContext = RuntimeContext.builder()
                .sessionId(ctx.taskId())
                .userId("local")
                .put(TaskExecution.class, ctx)
                .put(AgentTaskState.class, state)
                .build();

        Msg result;
        try {
            result = agent.call(input, runtimeContext).block();
        } catch (RuntimeException ex) {
            throw ModelInvoker.translate(ex, ctx);
        }
        ctx.ensureActive();
        if (result == null) {
            throw new AgentException("invalid_model_protocol", "模型 API 返回格式不正确");
        }
        if (state.protocolViolation() != null) {
            throw new AgentException("invalid_model_protocol", state.protocolViolation());
        }
        GenerateReason reason = result.getGenerateReason();
        // 框架在达到 maxIters 后会尝试自动总结；中间件已拦截该额外模型请求，
        // 这里以 MAX_ITERATIONS 或"第六轮仍返回工具调用"两种信号统一判定预算耗尽。
        if (reason == GenerateReason.MAX_ITERATIONS
                || (state.modelCalls() >= MAX_ROUNDS && state.lastRoundHadToolCalls())) {
            throw new AgentException("max_rounds_exceeded",
                    "模型连续调用工具超过 " + MAX_ROUNDS + " 轮");
        }
        if (reason == GenerateReason.INTERRUPTED) {
            throw new AgentException("cancelled", "任务已取消");
        }
        String text = extractText(result);
        if (text == null || text.isBlank()) {
            throw new AgentException("empty_answer", "模型没有返回可显示的回答");
        }
        return CapacityFormatter.formatCapacityText(displayAssetNames(text));
    }

    private Toolkit buildToolkit(TaskExecution ctx, AgentTaskState state) {
        ToolkitConfig config = ToolkitConfig.builder()
                // 按模型返回顺序串行处理同轮工具调用
                .parallel(false)
                .executionConfig(ExecutionConfig.builder().maxAttempts(1).build())
                .build();
        Toolkit toolkit = new Toolkit(config);
        for (ToolSpec spec : toolRegistry.allTools()) {
            toolkit.registerAgentTool(new ToolSpecAgentTool(spec, toolExecutor, state, ctx, objectMapper));
        }
        return toolkit;
    }

    private static Msg toMsg(ChatMessage message) {
        if (message instanceof ChatMessage.UserMessage user) {
            return Msg.builder().name("user").role(MsgRole.USER).textContent(user.content()).build();
        }
        if (message instanceof ChatMessage.AssistantMessage assistant) {
            return Msg.builder().name("assistant").role(MsgRole.ASSISTANT)
                    .textContent(assistant.content() == null ? "" : assistant.content()).build();
        }
        return null;
    }

    private static String extractText(Msg message) {
        StringBuilder builder = new StringBuilder();
        for (ContentBlock block : message.getContent()) {
            if (block instanceof TextBlock text && text.getText() != null) {
                builder.append(text.getText());
            }
        }
        return builder.toString();
    }

    /** 面向用户的回答优先使用 display_name：把模型复述的内部资产标识替换为展示名。 */
    public String displayAssetNames(String answer) {
        if (answer == null) {
            return null;
        }
        List<AssetConfig> assets = new ArrayList<>(assetRegistry.all());
        assets.sort(Comparator.comparingInt((AssetConfig asset) -> asset.name().length()).reversed());
        String result = answer;
        for (AssetConfig asset : assets) {
            String displayName = asset.displayName();
            if (displayName != null && !displayName.equals(asset.name())) {
                result = result.replace(asset.name(), displayName);
            }
        }
        return result;
    }

    /**
     * 把已有 ToolSpec（名称、描述、JSON Schema 参数定义）适配为 AgentScope {@link AgentTool}：
     * Toolkit 只负责工具定义分发与调用路由，实际校验、执行、去重、事件与审计统一进入 {@link ToolExecutor}。
     */
    static final class ToolSpecAgentTool implements AgentTool {

        private final ToolSpec spec;
        private final ToolExecutor toolExecutor;
        private final AgentTaskState state;
        private final TaskExecution ctx;
        private final Map<String, Object> parameters;

        ToolSpecAgentTool(ToolSpec spec, ToolExecutor toolExecutor, AgentTaskState state, TaskExecution ctx,
                          ObjectMapper objectMapper) {
            this.spec = spec;
            this.toolExecutor = toolExecutor;
            this.state = state;
            this.ctx = ctx;
            this.parameters = parseSchema(objectMapper, spec.inputSchemaJson());
        }

        private static Map<String, Object> parseSchema(ObjectMapper mapper, String schemaJson) {
            try {
                LinkedHashMap<String, Object> parsed = mapper.readValue(schemaJson,
                        new TypeReference<LinkedHashMap<String, Object>>() {
                        });
                return parsed == null ? new LinkedHashMap<>() : parsed;
            } catch (Exception ex) {
                return new LinkedHashMap<>();
            }
        }

        @Override
        public String getName() {
            return spec.name();
        }

        @Override
        public String getDescription() {
            return spec.description();
        }

        @Override
        public Map<String, Object> getParameters() {
            return parameters;
        }

        @Override
        public boolean isReadOnly() {
            return true;
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            return Mono.fromCallable(() -> {
                ctx.ensureActive();
                ToolUseBlock use = param.getToolUseBlock();
                if (use.getId() == null || use.getId().isBlank()
                        || use.getName() == null || use.getName().isBlank()) {
                    String message = "模型返回了无效的工具调用（缺少调用标识或名称）";
                    state.markProtocolViolation(message);
                    throw new AgentException("invalid_model_protocol", message);
                }
                String arguments = use.getContent();
                if (arguments == null || arguments.isBlank()) {
                    Map<String, Object> input = use.getInput();
                    arguments = writeJson(input == null ? Map.of() : input);
                }
                ToolCall call = new ToolCall(use.getId(), use.getName(), arguments);
                int round = state.currentRound();
                ToolExecution outcome = toolExecutor.execute(call, state.currentSnapshot(), ctx, round);
                if (outcome.loadedSkill() != null) {
                    // 成功加载的技能记入下一轮可用集合（本轮快照保持不变）
                    state.addLoadedSkill(outcome.loadedSkill());
                }
                return ToolResultBlock.of(use.getId(), use.getName(),
                        TextBlock.builder().text(outcome.modelContent()).build());
            });
        }

        private String writeJson(Object value) {
            try {
                return new ObjectMapper().writeValueAsString(value);
            } catch (Exception ex) {
                return "{}";
            }
        }
    }
}