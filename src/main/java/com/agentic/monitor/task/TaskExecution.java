package com.agentic.monitor.task;

import com.agentic.monitor.agent.AgentException;
import com.agentic.monitor.agent.ToolExecution;
import com.agentic.monitor.model.ModelUsage;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 任务执行上下文：供 Agent 与工具使用，负责取消/超时检查、事件发布、用量累计、
 * 重复 callId 缓存与工具调用审计记录。
 */
public class TaskExecution {

    private final TaskRuntime runtime;
    private final ToolCallRepository toolCallRepository;
    private final ConcurrentHashMap<String, ToolExecution> outcomesByCallId = new ConcurrentHashMap<>();

    public TaskExecution(TaskRuntime runtime, ToolCallRepository toolCallRepository) {
        this.runtime = runtime;
        this.toolCallRepository = toolCallRepository;
    }

    public String taskId() {
        return runtime.taskId();
    }

    public TaskRuntime runtime() {
        return runtime;
    }

    public Instant deadline() {
        return runtime.deadline();
    }

    public long remainingMillis() {
        return Duration.between(Instant.now(), runtime.deadline()).toMillis();
    }

    public boolean isCancelled() {
        return runtime.isCancelRequested() || runtime.isTerminalNow() || Thread.currentThread().isInterrupted();
    }

    /** 在每次模型调用与工具调用之前检查取消/超时/中断。 */
    public void ensureActive() {
        if (runtime.isCancelRequested() || runtime.isTerminalNow() || Thread.currentThread().isInterrupted()) {
            throw new AgentException("cancelled", "任务已取消");
        }
        if (Instant.now().isAfter(runtime.deadline())) {
            throw new AgentException("task_timeout", "任务执行超时");
        }
    }

    public void publish(String type, String summary, Map<String, Object> detail) {
        runtime.publish(type, summary, detail);
    }

    /** 累加一轮模型调用的 Token 用量与耗时；用量缺失时标记为未知。 */
    public void onModelRound(ModelUsage usage, long durationMs) {
        runtime.rounds.incrementAndGet();
        runtime.modelDurationMs.addAndGet(Math.max(0, durationMs));
        if (usage != null && usage.known()) {
            runtime.promptTokens.addAndGet(usage.prompt());
            runtime.completionTokens.addAndGet(usage.completion());
            runtime.totalTokens.addAndGet(usage.total());
        } else {
            runtime.usageMissing.set(true);
        }
    }

    public ToolExecution cachedOutcome(String callId) {
        return outcomesByCallId.get(callId);
    }

    public void rememberOutcome(String callId, ToolExecution outcome) {
        outcomesByCallId.put(callId, outcome);
    }

    /** 持久化工具调用记录；同一任务同一 callId 仅记录一次。 */
    public void recordToolCall(int round, String callId, String toolName, String asset, String displayName,
                               Instant startedAt, long durationMs, ToolExecution outcome) {
        ToolCallRecord record = new ToolCallRecord(
                runtime.taskId(), round, callId, toolName, asset == null ? displayName : asset,
                startedAt, durationMs, outcome.ok() ? "SUCCESS" : "FAILED", outcome.errorCode(),
                outcome.resultSummary() != null ? outcome.resultSummary() : outcome.errorMessage());
        boolean inserted;
        try {
            inserted = toolCallRepository.insert(record);
        } catch (RuntimeException ex) {
            inserted = false;
        }
        if (inserted) {
            runtime.toolCallCount.incrementAndGet();
        }
    }

    public void addObservationRef(Map<String, Object> ref) {
        if (ref != null && !ref.isEmpty()) {
            runtime.observationRefs.add(ref);
        }
    }

    public List<Map<String, Object>> observationRefs() {
        return List.copyOf(runtime.observationRefs);
    }
}