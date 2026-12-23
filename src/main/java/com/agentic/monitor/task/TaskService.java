package com.agentic.monitor.task;

import com.agentic.monitor.agent.AgentException;
import com.agentic.monitor.agent.DiagnosticAgent;
import com.agentic.monitor.api.ApiException;
import com.agentic.monitor.config.AppProperties;
import com.agentic.monitor.model.ChatMessage;
import com.agentic.monitor.model.ModelClient;
import com.agentic.monitor.util.Sanitizer;
import com.agentic.monitor.util.Times;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 任务生命周期管理：有界线程池与有界排队、会话互斥、总超时、幂等取消、
 * SSE 事件订阅/回放、终态只写一次与资源释放、重启后的未完成任务兜底。
 */
@Service
public class TaskService {

    private static final long SSE_TIMEOUT_MILLIS = 300_000L;
    private static final long RUNTIME_RETENTION_MINUTES = 15L;

    private final DiagnosticAgent agent;
    private final SessionStore sessionStore;
    private final TaskRepository taskRepository;
    private final ToolCallRepository toolCallRepository;
    private final ModelClient modelClient;
    private final AppProperties properties;
    private final ObjectMapper objectMapper;
    private final ThreadPoolExecutor taskExecutor;
    private final ScheduledExecutorService timer;
    private final ConcurrentHashMap<String, TaskRuntime> runtimes = new ConcurrentHashMap<>();

    public TaskService(DiagnosticAgent agent, SessionStore sessionStore, TaskRepository taskRepository,
                       ToolCallRepository toolCallRepository, ModelClient modelClient,
                       AppProperties properties, ObjectMapper objectMapper) {
        this.agent = agent;
        this.sessionStore = sessionStore;
        this.taskRepository = taskRepository;
        this.toolCallRepository = toolCallRepository;
        this.modelClient = modelClient;
        this.properties = properties;
        this.objectMapper = objectMapper;

        AppProperties.Limits limits = properties.getLimits();
        int maxConcurrent = Math.max(1, limits.getMaxConcurrentTasks());
        BlockingQueue<Runnable> queue = limits.getQueueCapacity() <= 0
                ? new SynchronousQueue<>() : new ArrayBlockingQueue<>(Math.max(1, limits.getQueueCapacity()));
        AtomicInteger workerCounter = new AtomicInteger();
        ThreadFactory workerFactory = runnable -> {
            Thread thread = new Thread(runnable, "task-worker-" + workerCounter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        this.taskExecutor = new ThreadPoolExecutor(maxConcurrent, maxConcurrent, 0L, TimeUnit.MILLISECONDS,
                queue, workerFactory, new ThreadPoolExecutor.AbortPolicy());
        this.timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "task-timer");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** 提交问题：会话互斥（409）、队列已满（429）、成功返回 202 视图数据。 */
    public TaskAccepted submit(String question, String sessionIdInput) {
        String sessionId = sessionIdInput == null || sessionIdInput.isBlank()
                ? UUID.randomUUID().toString() : sessionIdInput;
        SessionStore.SessionContext session = sessionStore.getOrCreate(sessionId);
        String taskId = UUID.randomUUID().toString();
        if (!session.tryActivate(taskId)) {
            String activeTaskId = session.activeTaskId();
            TaskRuntime active = activeTaskId == null ? null : runtimes.get(activeTaskId);
            if (active != null && !active.isTerminalNow()) {
                throw new ApiException(HttpStatus.CONFLICT, "session_busy",
                        "该会话已有任务正在执行，请等待完成或取消后再提交", activeTaskId);
            }
            // 兜底：活动任务已进入终态但释放动作尚未完成
            if (activeTaskId != null) {
                session.release(activeTaskId);
            }
            if (!session.tryActivate(taskId)) {
                throw new ApiException(HttpStatus.CONFLICT, "session_busy",
                        "该会话已有任务正在执行，请等待完成或取消后再提交", session.activeTaskId());
            }
        }

        Instant createdAt = Instant.now();
        Instant deadline = createdAt.plus(properties.getTaskTimeout());
        TaskRuntime runtime = new TaskRuntime(taskId, sessionId, question, createdAt, deadline,
                properties.getEvents().getMaxPerTask(), objectMapper);
        TaskSnapshot initial = new TaskSnapshot(taskId, sessionId, question, TaskStatus.QUEUED, createdAt,
                null, null, modelClient.name(), 0, null, null, null, false, null, null, null, null, "[]");
        try {
            taskRepository.insert(initial);
        } catch (RuntimeException ex) {
            session.release(taskId);
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "storage_error", "任务保存失败");
        }
        runtimes.put(taskId, runtime);
        ScheduledFuture<?> timeoutFuture = timer.schedule(() -> onTimeout(taskId),
                Math.max(1L, properties.getTaskTimeout().toMillis()), TimeUnit.MILLISECONDS);
        runtime.setTimeoutFuture(timeoutFuture);
        try {
            Future<?> future = taskExecutor.submit(() -> runTask(runtime));
            runtime.setFuture(future);
        } catch (RejectedExecutionException ex) {
            // 有界队列已满：直接进入终态并返回 429，不无限排队。
            finishTerminal(runtime, TaskStatus.FAILED, "queue_full", "任务队列已满，请稍后再试", null, null);
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "queue_full", "任务队列已满，请稍后再试", taskId);
        }
        return new TaskAccepted(taskId, sessionId, TaskStatus.QUEUED.name());
    }

    private void runTask(TaskRuntime runtime) {
        runtime.setWorkerThread(Thread.currentThread());
        Instant startedAt = Instant.now();
        if (!runtime.markRunning(startedAt)) {
            runtime.setWorkerThread(null);
            return;
        }
        try {
            taskRepository.markRunning(runtime.taskId(), startedAt);
        } catch (RuntimeException ex) {
            // 数据库异常不阻止内存中的任务继续；终态仍会尝试写入
        }
        LinkedHashMap<String, Object> startedDetail = new LinkedHashMap<>();
        startedDetail.put("model", modelClient.name());
        startedDetail.put("demo", modelClient.demo());
        runtime.publish(TaskEvent.TASK_STARTED, "任务开始执行", startedDetail);
        TaskExecution execution = new TaskExecution(runtime, toolCallRepository);
        SessionStore.SessionContext session = sessionStore.get(runtime.sessionId());
        try {
            List<ChatMessage> history = session == null ? List.of() : session.historySnapshot();
            String answer = agent.run(runtime.question(), history, execution);
            if (runtime.isCancelRequested() || runtime.isTerminalNow()) {
                return;
            }
            finishTerminal(runtime, TaskStatus.SUCCESS, null, null, answer, () -> {
                if (session != null) {
                    session.commitExchange(runtime.question(), answer);
                }
            });
        } catch (AgentException ex) {
            if (runtime.isTerminalNow()) {
                return;
            }
            if (runtime.isCancelRequested() || "interrupted".equals(ex.getErrorCode())) {
                finishTerminal(runtime, TaskStatus.CANCELLED, "cancelled", "任务已取消", null, null);
                return;
            }
            TaskStatus status = "task_timeout".equals(ex.getErrorCode()) ? TaskStatus.TIMEOUT : TaskStatus.FAILED;
            finishTerminal(runtime, status, ex.getErrorCode(), ex.getMessage(), null, null);
        } catch (RuntimeException ex) {
            if (!runtime.isTerminalNow()) {
                finishTerminal(runtime, TaskStatus.FAILED, "internal_error", "任务执行失败", null, null);
            }
        } finally {
            Thread.interrupted();
            runtime.setWorkerThread(null);
        }
    }

    private void onTimeout(String taskId) {
        TaskRuntime runtime = runtimes.get(taskId);
        if (runtime == null || runtime.isTerminalNow()) {
            return;
        }
        runtime.requestCancel();
        Future<?> future = runtime.future();
        if (runtime.status() == TaskStatus.QUEUED && future != null) {
            future.cancel(false);
        }
        finishTerminal(runtime, TaskStatus.TIMEOUT, "task_timeout", "任务执行超时", null, null);
        Thread worker = runtime.workerThread();
        if (worker != null) {
            worker.interrupt();
        }
    }

    /** 幂等取消：终态任务重复取消只返回当前状态。 */
    public TaskView cancel(String taskId) {
        TaskRuntime runtime = runtimes.get(taskId);
        if (runtime == null) {
            TaskSnapshot snapshot = taskRepository.findById(taskId)
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "task_not_found", "任务不存在"));
            return buildView(snapshot, null, null);
        }
        TaskStatus current = runtime.status();
        if (!current.terminal()) {
            runtime.requestCancel();
            Future<?> future = runtime.future();
            if (current == TaskStatus.QUEUED && future != null) {
                future.cancel(false);
            }
            finishTerminal(runtime, TaskStatus.CANCELLED, "cancelled", "任务已取消", null, null);
            Thread worker = runtime.workerThread();
            if (worker != null) {
                worker.interrupt();
            }
        }
        return getView(taskId);
    }

    public TaskView getView(String taskId) {
        TaskRuntime runtime = runtimes.get(taskId);
        if (runtime != null) {
            TaskSnapshot snapshot = buildSnapshot(runtime);
            int toolCalls = runtime.toolCallCount.get();
            return buildView(snapshot, runtime.eventsSnapshot(), toolCalls);
        }
        TaskSnapshot snapshot = taskRepository.findById(taskId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "task_not_found", "任务不存在"));
        List<TaskEvent> events = List.of(synthesizedFinish(snapshot));
        return buildView(snapshot, events, toolCallRepository.countByTaskId(taskId));
    }

    /** 订阅 SSE：运行中实时推送，已终态则回放事件并关闭；无运行时从数据库快照合成结束事件。 */
    public SseEmitter subscribe(String taskId) {
        TaskRuntime runtime = runtimes.get(taskId);
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MILLIS);
        if (runtime != null) {
            runtime.subscribe(emitter);
            return emitter;
        }
        TaskSnapshot snapshot = taskRepository.findById(taskId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "task_not_found", "任务不存在"));
        TaskEvent finished = synthesizedFinish(snapshot);
        try {
            emitter.send(SseEmitter.event().id("1").name(TaskEvent.TASK_FINISHED)
                    .data(finished, MediaType.APPLICATION_JSON));
            emitter.complete();
        } catch (IOException | RuntimeException ex) {
            emitter.completeWithError(ex);
        }
        return emitter;
    }

    private boolean finishTerminal(TaskRuntime runtime, TaskStatus status, String errorCode, String errorMessage,
                                   String answer, Runnable onSuccess) {
        Instant now = Instant.now();
        long durationMs = Math.max(0, Duration.between(runtime.createdAt(), now).toMillis());
        LinkedHashMap<String, Object> detail = new LinkedHashMap<>();
        detail.put("status", status.name());
        detail.put("duration_ms", durationMs);
        detail.put("rounds", runtime.rounds.get());
        detail.put("tool_calls", runtime.toolCallCount.get());
        if (errorCode != null) {
            detail.put("error_code", errorCode);
            detail.put("error", errorMessage);
        }
        String summary = switch (status) {
            case SUCCESS -> "任务完成";
            case FAILED -> "任务失败：" + (errorCode == null ? "unknown_error" : errorCode)
                    + (errorMessage == null ? "" : "（" + Sanitizer.truncate(errorMessage, 120) + "）");
            case TIMEOUT -> "任务超时";
            case CANCELLED -> "任务已取消";
            default -> status.name();
        };
        boolean transitioned = runtime.finishAndPublish(status, now, answer, errorCode, errorMessage, summary, detail);
        if (!transitioned) {
            return false;
        }
        runtime.cancelTimer();
        try {
            taskRepository.finish(buildSnapshot(runtime));
        } catch (RuntimeException ex) {
            // 终态在内存中已确定；记录持久化失败不影响事件与接口
        }
        if (status == TaskStatus.SUCCESS && onSuccess != null) {
            try {
                onSuccess.run();
            } catch (RuntimeException ignored) {
                // 会话上下文提交失败不影响任务结果
            }
        }
        SessionStore.SessionContext session = sessionStore.get(runtime.sessionId());
        if (session != null) {
            session.release(runtime.taskId());
        }
        timer.schedule(() -> runtimes.remove(runtime.taskId(), runtime),
                RUNTIME_RETENTION_MINUTES, TimeUnit.MINUTES);
        return true;
    }

    private TaskSnapshot buildSnapshot(TaskRuntime runtime) {
        int rounds = runtime.rounds.get();
        boolean usageKnown = rounds > 0 && !runtime.usageMissing.get();
        Integer prompt = usageKnown ? (int) runtime.promptTokens.get() : null;
        Integer completion = usageKnown ? (int) runtime.completionTokens.get() : null;
        Integer total = usageKnown ? (int) runtime.totalTokens.get() : null;
        Long modelDuration = rounds > 0 ? runtime.modelDurationMs.get() : null;
        return new TaskSnapshot(runtime.taskId(), runtime.sessionId(), runtime.question(), runtime.status(),
                runtime.createdAt(), runtime.startedAt(), runtime.finishedAt(), modelClient.name(), rounds,
                prompt, completion, total, usageKnown, modelDuration, runtime.errorCode(), runtime.errorMessage(),
                runtime.finalAnswer(), runtime.observationRefsJson());
    }

    private TaskView buildView(TaskSnapshot snapshot, List<TaskEvent> events, Integer toolCallCount) {
        Instant base = snapshot.finishedAt() != null ? snapshot.finishedAt() : Instant.now();
        long durationMs = snapshot.createdAt() == null ? 0L
                : Math.max(0L, Duration.between(snapshot.createdAt(), base).toMillis());
        int tools = toolCallCount == null ? 0 : toolCallCount;
        TaskStats stats = new TaskStats(durationMs, snapshot.rounds(), tools, snapshot.promptTokens(),
                snapshot.completionTokens(), snapshot.totalTokens(), snapshot.usageKnown(), snapshot.modelDurationMs());
        List<Map<String, Object>> observations = parseObservationRefs(snapshot.observationRefsJson());
        return new TaskView(
                snapshot.id(),
                snapshot.sessionId(),
                snapshot.question(),
                snapshot.status().name(),
                Times.isoOrNull(snapshot.createdAt()),
                Times.isoOrNull(snapshot.startedAt()),
                Times.isoOrNull(snapshot.finishedAt()),
                snapshot.model(),
                modelClient.demo(),
                snapshot.rounds(),
                snapshot.answer(),
                snapshot.errorCode(),
                snapshot.errorMessage(),
                stats,
                events == null ? List.of() : events,
                observations);
    }

    private TaskEvent synthesizedFinish(TaskSnapshot snapshot) {
        LinkedHashMap<String, Object> detail = new LinkedHashMap<>();
        detail.put("status", snapshot.status().name());
        long durationMs = snapshot.finishedAt() != null && snapshot.createdAt() != null
                ? Math.max(0L, Duration.between(snapshot.createdAt(), snapshot.finishedAt()).toMillis()) : 0L;
        detail.put("duration_ms", durationMs);
        detail.put("rounds", snapshot.rounds());
        if (snapshot.errorCode() != null) {
            detail.put("error_code", snapshot.errorCode());
            detail.put("error", snapshot.errorMessage());
        }
        String summary = switch (snapshot.status()) {
            case SUCCESS -> "任务完成";
            case FAILED -> "任务失败：" + (snapshot.errorCode() == null ? "unknown_error" : snapshot.errorCode());
            case TIMEOUT -> "任务超时";
            case CANCELLED -> "任务已取消";
            default -> "任务状态 " + snapshot.status().name();
        };
        Instant when = snapshot.finishedAt() != null ? snapshot.finishedAt() : snapshot.createdAt();
        return new TaskEvent(snapshot.id(), 1, TaskEvent.TASK_FINISHED,
                when == null ? Times.nowIso() : Times.iso(when), summary, detail);
    }

    private List<Map<String, Object>> parseObservationRefs(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Map<String, Object>> parsed = objectMapper.readValue(json,
                    new TypeReference<List<Map<String, Object>>>() {
                    });
            return parsed == null ? List.of() : parsed;
        } catch (Exception ex) {
            return List.of();
        }
    }

    /** 仅用于测试/诊断：当前保留的运行时数量。 */
    public int runtimeCount() {
        return runtimes.size();
    }

    @PreDestroy
    public void shutdown() {
        for (TaskRuntime runtime : new ArrayList<>(runtimes.values())) {
            runtime.requestCancel();
            Thread worker = runtime.workerThread();
            if (worker != null) {
                worker.interrupt();
            }
        }
        taskExecutor.shutdownNow();
        timer.shutdownNow();
    }
}