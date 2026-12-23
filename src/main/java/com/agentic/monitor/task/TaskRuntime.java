package com.agentic.monitor.task;

import com.agentic.monitor.util.Times;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 单个任务的运行时状态：状态机、取消标记、事件序列、SSE 订阅者与用量统计。
 * 终态只允许写入一次；终态之后不再发布普通事件，迟到结果无法覆盖终态。
 */
public final class TaskRuntime {

    private final String taskId;
    private final String sessionId;
    private final String question;
    private final Instant createdAt;
    private final Instant deadline;
    private final int maxEvents;
    private final ObjectMapper objectMapper;

    private final Object lock = new Object();
    private volatile TaskStatus status = TaskStatus.QUEUED;
    private volatile Instant startedAt;
    private volatile Instant finishedAt;
    private volatile boolean cancelRequested;
    private volatile Thread workerThread;
    private volatile Future<?> future;
    private volatile String finalAnswer;
    private volatile String errorCode;
    private volatile String errorMessage;

    private final AtomicLong seq = new AtomicLong(0);
    private final ArrayDeque<TaskEvent> events = new ArrayDeque<>();
    private final Set<SseEmitter> subscribers = new LinkedHashSet<>();
    private volatile java.util.concurrent.ScheduledFuture<?> timeoutFuture;

    public void setTimeoutFuture(java.util.concurrent.ScheduledFuture<?> timeoutFuture) {
        this.timeoutFuture = timeoutFuture;
    }

    public void cancelTimer() {
        java.util.concurrent.ScheduledFuture<?> future = this.timeoutFuture;
        if (future != null) {
            future.cancel(false);
        }
    }

    public final AtomicInteger rounds = new AtomicInteger();
    public final AtomicLong promptTokens = new AtomicLong();
    public final AtomicLong completionTokens = new AtomicLong();
    public final AtomicLong totalTokens = new AtomicLong();
    public final AtomicLong modelDurationMs = new AtomicLong();
    public final AtomicBoolean usageMissing = new AtomicBoolean(false);
    public final AtomicInteger toolCallCount = new AtomicInteger();
    public final CopyOnWriteArrayList<Map<String, Object>> observationRefs = new CopyOnWriteArrayList<>();

    public TaskRuntime(String taskId, String sessionId, String question, Instant createdAt, Instant deadline,
                       int maxEvents, ObjectMapper objectMapper) {
        this.taskId = taskId;
        this.sessionId = sessionId;
        this.question = question;
        this.createdAt = createdAt;
        this.deadline = deadline;
        this.maxEvents = Math.max(10, maxEvents);
        this.objectMapper = objectMapper;
    }

    public String taskId() {
        return taskId;
    }

    public String sessionId() {
        return sessionId;
    }

    public String question() {
        return question;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant deadline() {
        return deadline;
    }

    public TaskStatus status() {
        return status;
    }

    public Instant startedAt() {
        return startedAt;
    }

    public Instant finishedAt() {
        return finishedAt;
    }

    public String finalAnswer() {
        return finalAnswer;
    }

    public String errorCode() {
        return errorCode;
    }

    public String errorMessage() {
        return errorMessage;
    }

    public boolean isCancelRequested() {
        return cancelRequested;
    }

    public boolean isTerminalNow() {
        return status.terminal();
    }

    public void requestCancel() {
        cancelRequested = true;
    }

    public void setWorkerThread(Thread thread) {
        this.workerThread = thread;
    }

    public Thread workerThread() {
        return workerThread;
    }

    public void setFuture(Future<?> future) {
        this.future = future;
    }

    public Future<?> future() {
        return future;
    }

    /** QUEUED → RUNNING；若已被取消/超时则返回 false，工作线程应直接退出。 */
    public boolean markRunning(Instant now) {
        synchronized (lock) {
            if (status != TaskStatus.QUEUED) {
                return false;
            }
            status = TaskStatus.RUNNING;
            startedAt = now;
            return true;
        }
    }

    /**
     * 原子地写入终态并发布 task.finished：只有第一次调用生效（终态只写入一次）；
     * 在同一把锁内完成状态切换、事件发布与 SSE 关闭，订阅者不会看到"已终态但缺少结束事件"的中间态。
     */
    public boolean finishAndPublish(TaskStatus terminal, Instant now, String answer, String code, String message,
                                    String summary, Map<String, Object> detail) {
        if (!terminal.terminal()) {
            throw new IllegalArgumentException("not a terminal status");
        }
        synchronized (lock) {
            if (status.terminal()) {
                return false;
            }
            status = terminal;
            finishedAt = now;
            finalAnswer = answer;
            errorCode = code;
            errorMessage = message;
            TaskEvent event = new TaskEvent(taskId, seq.incrementAndGet(), TaskEvent.TASK_FINISHED, Times.iso(now),
                    summary, detail == null ? Map.of() : detail);
            events.addLast(event);
            while (events.size() > maxEvents) {
                events.removeFirst();
            }
            Iterator<SseEmitter> iterator = subscribers.iterator();
            while (iterator.hasNext()) {
                SseEmitter emitter = iterator.next();
                if (!send(emitter, event)) {
                    iterator.remove();
                }
            }
            for (SseEmitter emitter : subscribers) {
                try {
                    emitter.complete();
                } catch (RuntimeException ignored) {
                    // 客户端已断开
                }
            }
            subscribers.clear();
            return true;
        }
    }

    /**
     * 追加事件并推送给订阅者。终态之后不再发布普通事件，防止迟到结果覆盖终态。
     */
    public TaskEvent publish(String type, String summary, Map<String, Object> detail) {
        synchronized (lock) {
            if (status.terminal()) {
                return null;
            }
            TaskEvent event = new TaskEvent(taskId, seq.incrementAndGet(), type, Times.nowIso(), summary,
                    detail == null ? Map.of() : detail);
            events.addLast(event);
            while (events.size() > maxEvents) {
                events.removeFirst();
            }
            Iterator<SseEmitter> iterator = subscribers.iterator();
            while (iterator.hasNext()) {
                SseEmitter emitter = iterator.next();
                if (!send(emitter, event)) {
                    iterator.remove();
                }
            }
            return event;
        }
    }

    /**
     * 订阅 SSE：先回放已发生的事件（处理先完成后订阅），未终态时继续接收实时事件。
     */
    public void subscribe(SseEmitter emitter) {
        emitter.onCompletion(() -> removeSubscriber(emitter));
        emitter.onTimeout(() -> removeSubscriber(emitter));
        emitter.onError(error -> removeSubscriber(emitter));
        synchronized (lock) {
            boolean alive = true;
            for (TaskEvent event : events) {
                if (!send(emitter, event)) {
                    alive = false;
                    break;
                }
            }
            if (alive && !status.terminal()) {
                subscribers.add(emitter);
            } else {
                try {
                    emitter.complete();
                } catch (RuntimeException ignored) {
                    // 客户端已断开
                }
            }
        }
    }

    public void removeSubscriber(SseEmitter emitter) {
        synchronized (lock) {
            subscribers.remove(emitter);
        }
    }

    public void completeSubscribers() {
        synchronized (lock) {
            for (SseEmitter emitter : subscribers) {
                try {
                    emitter.complete();
                } catch (RuntimeException ignored) {
                    // 客户端已断开
                }
            }
            subscribers.clear();
        }
    }

    public int subscriberCount() {
        synchronized (lock) {
            return subscribers.size();
        }
    }

    public List<TaskEvent> eventsSnapshot() {
        synchronized (lock) {
            return new ArrayList<>(events);
        }
    }

    private boolean send(SseEmitter emitter, TaskEvent event) {
        try {
            emitter.send(SseEmitter.event()
                    .id(String.valueOf(event.seq()))
                    .name(event.type())
                    .data(event, org.springframework.http.MediaType.APPLICATION_JSON));
            return true;
        } catch (IOException | IllegalStateException ex) {
            return false;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public String observationRefsJson() {
        try {
            return objectMapper.writeValueAsString(observationRefs);
        } catch (Exception ex) {
            return "[]";
        }
    }
}