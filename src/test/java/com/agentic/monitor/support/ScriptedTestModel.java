package com.agentic.monitor.support;

import com.agentic.monitor.model.ModelException;
import com.agentic.monitor.model.ModelReply;
import com.agentic.monitor.model.ModelRequest;
import com.agentic.monitor.model.ModelUsage;
import com.agentic.monitor.model.ToolCall;
import com.agentic.monitor.model.ToolSpec;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** 测试用脚本化模型：按入队顺序逐轮返回预设回复，并记录每次请求。 */
public class ScriptedTestModel {

    public final List<ModelRequest> requests = new ArrayList<>();
    private final Deque<Object> replies = new ArrayDeque<>();

    public ScriptedTestModel reply(ModelReply reply) {
        replies.addLast(reply);
        return this;
    }

    public ScriptedTestModel reply(Function<ModelRequest, ModelReply> handler) {
        replies.addLast(handler);
        return this;
    }

    public ScriptedTestModel error(RuntimeException error) {
        replies.addLast(error);
        return this;
    }

    public static ModelReply toolCall(String id, String name, String argumentsJson) {
        return new ModelReply(null, List.of(new ToolCall(id, name, argumentsJson)), ModelUsage.UNKNOWN);
    }

    public static ModelReply toolCalls(ToolCall... calls) {
        return new ModelReply(null, List.of(calls), ModelUsage.UNKNOWN);
    }

    public static ModelReply answer(String content) {
        return new ModelReply(content, List.of(), ModelUsage.UNKNOWN);
    }

    public static ModelReply answer(String content, int promptTokens, int completionTokens) {
        return new ModelReply(content, List.of(), new ModelUsage(promptTokens, completionTokens,
                promptTokens + completionTokens));
    }

    public static List<String> toolNames(ModelRequest request) {
        return request.tools().stream().map(ToolSpec::name).toList();
    }

    public static Map<String, Object> asMap(String json) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(json,
                    new com.fasterxml.jackson.core.type.TypeReference<java.util.LinkedHashMap<String, Object>>() {
                    });
        } catch (Exception ex) {
            throw new IllegalStateException("invalid json: " + json, ex);
        }
    }

    public String name() {
        return "test-model";
    }

    public boolean demo() {
        return true;
    }

    public synchronized ModelReply complete(ModelRequest request) {
        requests.add(request);
        Object next = replies.pollFirst();
        if (next == null) {
            throw new ModelException("script_exhausted", "no scripted reply");
        }
        if (next instanceof ModelReply reply) {
            return reply;
        }
        if (next instanceof RuntimeException error) {
            throw error;
        }
        @SuppressWarnings("unchecked")
        Function<ModelRequest, ModelReply> handler = (Function<ModelRequest, ModelReply>) next;
        return handler.apply(request);
    }
}