package com.agentic.monitor.task;

import com.agentic.monitor.model.ChatMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 会话存储：同一会话同时只允许一个任务；上下文只保留最近若干轮问答（有界），
 * 技能授权与本次实时观测不在会话中保存，每个新问题都从空开始。
 */
@Component
public class SessionStore {

    private static final int MAX_SESSIONS = 1000;

    private final ConcurrentHashMap<String, SessionContext> sessions = new ConcurrentHashMap<>();
    private final int maxExchanges;
    private final int maxContextChars;

    public SessionStore(@Value("${app.session.max-exchanges:6}") int maxExchanges,
                        @Value("${app.session.max-context-chars:12000}") int maxContextChars) {
        this.maxExchanges = Math.max(1, maxExchanges);
        this.maxContextChars = Math.max(500, maxContextChars);
    }

    public SessionContext getOrCreate(String sessionId) {
        SessionContext existing = sessions.get(sessionId);
        if (existing != null) {
            return existing;
        }
        if (sessions.size() >= MAX_SESSIONS) {
            evictInactive();
        }
        return sessions.computeIfAbsent(sessionId, SessionContext::new);
    }

    /** 仅查找已有会话，不创建。 */
    public SessionContext get(String sessionId) {
        return sessions.get(sessionId);
    }

    private void evictInactive() {
        int removed = 0;
        for (String key : new ArrayList<>(sessions.keySet())) {
            SessionContext context = sessions.get(key);
            if (context != null && !context.isActive() && sessions.remove(key, context)) {
                if (++removed >= MAX_SESSIONS / 2) {
                    break;
                }
            }
        }
    }

    /** 单个会话上下文：活动任务 + 有界历史问答。 */
    public final class SessionContext {
        private final String id;
        private String activeTaskId;
        private final Deque<ChatMessage> history = new ArrayDeque<>();

        private SessionContext(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        /** 同一会话同时只运行一个任务；已有活动任务时返回 false。 */
        public synchronized boolean tryActivate(String taskId) {
            if (activeTaskId != null) {
                return false;
            }
            activeTaskId = taskId;
            return true;
        }

        public synchronized String activeTaskId() {
            return activeTaskId;
        }

        public synchronized boolean isActive() {
            return activeTaskId != null;
        }

        public synchronized void release(String taskId) {
            if (activeTaskId != null && activeTaskId.equals(taskId)) {
                activeTaskId = null;
            }
        }

        public synchronized List<ChatMessage> historySnapshot() {
            return List.copyOf(history);
        }

        /** 仅任务成功结束时追加一轮问答，并裁剪到有界上下文。 */
        public synchronized void commitExchange(String question, String answer) {
            List<ChatMessage> pairs = new ArrayList<>(history);
            pairs.add(new ChatMessage.UserMessage(question));
            pairs.add(new ChatMessage.AssistantMessage(answer == null ? "" : answer, List.of()));
            int maxMessages = maxExchanges * 2;
            if (pairs.size() > maxMessages) {
                pairs = pairs.subList(pairs.size() - maxMessages, pairs.size());
            }
            Deque<ChatMessage> kept = new ArrayDeque<>(pairs);
            while (kept.size() > 2 && charCount(kept) > maxContextChars) {
                kept.removeFirst();
                kept.removeFirst();
            }
            if (charCount(kept) > maxContextChars && kept.size() == 2) {
                ChatMessage user = kept.peekFirst();
                ChatMessage assistant = kept.peekLast();
                int questionChars = user instanceof ChatMessage.UserMessage message ? message.content().length() : 0;
                int allowed = Math.max(0, maxContextChars - questionChars);
                String content = assistant instanceof ChatMessage.AssistantMessage message && message.content() != null
                        ? message.content() : "";
                if (content.length() > allowed) {
                    content = content.substring(0, allowed);
                }
                kept.clear();
                kept.addLast(user);
                kept.addLast(new ChatMessage.AssistantMessage(content, List.of()));
            }
            history.clear();
            history.addAll(kept);
        }

        private int charCount(Deque<ChatMessage> messages) {
            int total = 0;
            for (ChatMessage message : messages) {
                if (message instanceof ChatMessage.UserMessage user) {
                    total += user.content().length();
                } else if (message instanceof ChatMessage.AssistantMessage assistant && assistant.content() != null) {
                    total += assistant.content().length();
                }
            }
            return total;
        }
    }
}