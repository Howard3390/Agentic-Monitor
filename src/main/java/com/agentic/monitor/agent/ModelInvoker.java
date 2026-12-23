package com.agentic.monitor.agent;

import com.agentic.monitor.config.AppProperties;
import com.agentic.monitor.model.ModelUsage;
import com.agentic.monitor.model.ToolSpec;
import com.agentic.monitor.task.TaskExecution;
import com.agentic.monitor.task.TaskStatus;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ModelHttpException;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.model.transport.HttpTransportException;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * AgentScope 模型调用边界：以 {@link MiddlewareBase#onModelCall} 中间件接入
 * 单轮模型超时、并发上限、轮次预算、每轮技能快照过滤工具、以及每轮耗时与 Token 统计。
 *
 * <p>同时拦截 ReActAgent 达到 maxIters 后自动发出的"总结"模型请求（tools 为 null），
 * 避免额外模型调用；耗尽六轮预算时统一以 {@code max_rounds_exceeded} 终止。</p>
 */
@Component
public class ModelInvoker {

    private final AppProperties properties;
    private final Semaphore permits;

    public ModelInvoker(AppProperties properties) {
        this.properties = properties;
        this.permits = new Semaphore(Math.max(1, properties.getLimits().getMaxConcurrentModelCalls()), true);
    }

    /** 为单个任务创建独立的模型调用中间件（内部状态不跨任务共享）。 */
    public MiddlewareBase createTaskMiddleware(TaskExecution ctx, AgentTaskState state, ToolRegistry toolRegistry) {
        return new TaskModelMiddleware(ctx, state, toolRegistry);
    }

    private final class TaskModelMiddleware implements MiddlewareBase {

        private final TaskExecution ctx;
        private final AgentTaskState state;
        private final ToolRegistry toolRegistry;

        private TaskModelMiddleware(TaskExecution ctx, AgentTaskState state, ToolRegistry toolRegistry) {
            this.ctx = ctx;
            this.state = state;
            this.toolRegistry = toolRegistry;
        }

        @Override
        public Flux<AgentEvent> onModelCall(Agent agent, RuntimeContext runtimeContext, ModelCallInput input,
                                            Function<ModelCallInput, Flux<AgentEvent>> next) {
            // ReActAgent 在 iter >= maxIters 时会发起自动总结请求（tools == null）：直接终止，不发出额外模型请求。
            if (input.tools() == null) {
                return Flux.error(new AgentException("max_rounds_exceeded",
                        "模型连续调用工具超过 " + DiagnosticAgent.MAX_ROUNDS + " 轮"));
            }
            if (state.protocolViolation() != null) {
                return Flux.error(new AgentException("invalid_model_protocol", state.protocolViolation()));
            }
            try {
                ctx.ensureActive();
            } catch (AgentException ex) {
                return Flux.error(ex);
            }
            int round = state.beginModelRound();
            if (round > DiagnosticAgent.MAX_ROUNDS) {
                return Flux.error(new AgentException("max_rounds_exceeded",
                        "模型连续调用工具超过 " + DiagnosticAgent.MAX_ROUNDS + " 轮"));
            }
            // 冻结本轮技能快照：同一份快照同时决定模型可见工具与服务端执行权限。
            Set<String> snapshot = state.freezeSnapshot();
            Set<String> allowedNames = toolRegistry.visibleTools(snapshot).stream()
                    .map(ToolSpec::name).collect(Collectors.toSet());
            List<ToolSchema> filteredTools = input.tools().stream()
                    .filter(schema -> allowedNames.contains(schema.getName()))
                    .toList();
            ModelCallInput guarded = new ModelCallInput(input.messages(), filteredTools, input.options(),
                    input.model());
            long remaining = ctx.remainingMillis();
            if (remaining <= 0) {
                return Flux.error(new AgentException("task_timeout", "任务执行超时"));
            }
            long waitMillis = Math.max(1L, Math.min(properties.getModelRoundTimeout().toMillis(), remaining));
            return Flux.defer(() -> {
                try {
                    ctx.ensureActive();
                } catch (AgentException ex) {
                    return Flux.error(ex);
                }
                if (!permits.tryAcquire()) {
                    return Flux.error(new AgentException("model_busy", "模型调用并发已满，请稍后再试"));
                }
                long startNanos = System.nanoTime();
                AtomicBoolean counted = new AtomicBoolean(false);
                AtomicReference<ChatUsage> capturedUsage = new AtomicReference<>();
                Flux<AgentEvent> stream;
                try {
                    stream = next.apply(guarded);
                } catch (RuntimeException ex) {
                    permits.release();
                    return Flux.error(translate(ex, ctx));
                }
                return stream
                        .handle((AgentEvent event, reactor.core.publisher.SynchronousSink<AgentEvent> sink) -> {
                            if (event instanceof ToolCallStartEvent start) {
                                String toolCallId = start.getToolCallId();
                                String toolCallName = start.getToolCallName();
                                if (toolCallId == null || toolCallId.isBlank()
                                        || toolCallName == null || toolCallName.isBlank()) {
                                    // 无效协议：模型返回的工具调用缺少调用标识或名称，立即终止且不执行该调用
                                    String message = "模型返回了无效的工具调用（缺少调用标识或名称）";
                                    state.markProtocolViolation(message);
                                    sink.error(new AgentException("invalid_model_protocol", message));
                                    return;
                                }
                                state.markToolCallInCurrentRound();
                            }
                            if (event instanceof ModelCallEndEvent end && end.getUsage() != null) {
                                capturedUsage.set(end.getUsage());
                            }
                            sink.next(event);
                        })
                        .timeout(Duration.ofMillis(waitMillis))
                        .onErrorMap(error -> translate(error, ctx))
                        .doFinally(signal -> {
                            permits.release();
                            long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
                            if (counted.compareAndSet(false, true)) {
                                // 每轮模型请求只累计一次耗时与用量；缺失用量按未知处理
                                ctx.onModelRound(toModelUsage(capturedUsage.get()), durationMs);
                            }
                        });
            });
        }
    }

    /**
     * 模型输出协议校验装饰器：在响应进入 AgentScope 推理/工具流程之前检查每个工具调用块，
     * 缺少调用标识或名称时立即以 {@code invalid_model_protocol} 终止（避免框架静默丢弃后继续请求模型）。
     */
    public static Model wrapModel(Model delegate) {
        return new Model() {
            @Override
            public Flux<ChatResponse> stream(List<io.agentscope.core.message.Msg> messages,
                                             List<ToolSchema> tools, io.agentscope.core.model.GenerateOptions options) {
                return delegate.stream(messages, tools, options).handle((ChatResponse response,
                        reactor.core.publisher.SynchronousSink<ChatResponse> sink) -> {
                    if (response != null && response.getContent() != null) {
                        for (ContentBlock block : response.getContent()) {
                            if (block instanceof ToolUseBlock use) {
                                String id = use.getId();
                                String name = use.getName();
                                if (id == null || id.isBlank() || name == null || name.isBlank()) {
                                    sink.error(new AgentException("invalid_model_protocol",
                                            "模型返回了无效的工具调用（缺少调用标识或名称）"));
                                    return;
                                }
                            }
                        }
                    }
                    sink.next(response);
                });
            }

            @Override
            public String getModelName() {
                return delegate.getModelName();
            }

            @Override
            public int getContextWindowSize() {
                return delegate.getContextWindowSize();
            }

            @Override
            public boolean supportsNativeStructuredOutput() {
                return delegate.supportsNativeStructuredOutput();
            }

            @Override
            public boolean supportsNativeStructuredOutputWithTools() {
                return delegate.supportsNativeStructuredOutputWithTools();
            }
        };
    }

    static ModelUsage toModelUsage(ChatUsage usage) {
        if (usage == null) {
            return ModelUsage.UNKNOWN;
        }
        return new ModelUsage(usage.getInputTokens(), usage.getOutputTokens(), usage.getTotalTokens());
    }

    /**
     * 把 AgentScope / Reactor 异常翻译为安全错误码与脱敏消息，不携带原始响应体、请求头或 API Key。
     */
    public static AgentException translate(Throwable error, TaskExecution ctx) {
        AgentException existing = find(error, AgentException.class);
        if (existing != null) {
            return existing;
        }
        if (ctx != null && ctx.runtime() != null) {
            TaskStatus status = ctx.runtime().status();
            if (status == TaskStatus.TIMEOUT) {
                return new AgentException("task_timeout", "任务执行超时");
            }
            if (status == TaskStatus.CANCELLED) {
                return new AgentException("cancelled", "任务已取消");
            }
        }
        ModelHttpException http = find(error, ModelHttpException.class);
        if (http != null && http.getStatusCode() != null) {
            return new AgentException("model_http_error", "模型 API 返回 HTTP " + http.getStatusCode());
        }
        HttpTransportException transport = find(error, HttpTransportException.class);
        if (transport != null && transport.getStatusCode() != null && transport.isHttpError()) {
            return new AgentException("model_http_error", "模型 API 返回 HTTP " + transport.getStatusCode());
        }
        if (hasTimeout(error)) {
            if (ctx != null && Instant.now().isAfter(ctx.deadline())) {
                return new AgentException("task_timeout", "任务执行超时");
            }
            return new AgentException("model_timeout", "模型调用超时");
        }
        if (transport != null || find(error, IOException.class) != null) {
            return new AgentException("model_connection_failed", "模型 API 连接失败");
        }
        com.agentic.monitor.model.ModelException modelError =
                find(error, com.agentic.monitor.model.ModelException.class);
        if (modelError != null) {
            return new AgentException(modelError.getErrorCode(), modelError.getMessage());
        }
        return new AgentException("model_call_failed", "模型 API 调用失败");
    }

    private static boolean hasTimeout(Throwable error) {
        Throwable current = error;
        int depth = 0;
        while (current != null && depth++ < 12) {
            if (current instanceof java.util.concurrent.TimeoutException
                    || current.getClass().getSimpleName().contains("Timeout")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    public static <T> T find(Throwable error, Class<T> type) {
        Throwable current = error;
        int depth = 0;
        while (current != null && depth++ < 15) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
            current = current.getCause();
        }
        return null;
    }

    @SuppressWarnings("unused")
    private static long millis(long nanos) {
        return TimeUnit.NANOSECONDS.toMillis(nanos);
    }
}