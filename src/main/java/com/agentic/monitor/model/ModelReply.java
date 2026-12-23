package com.agentic.monitor.model;

import java.util.List;

/** 模型单轮回复：最终文本或工具调用请求，以及可选用量。 */
public record ModelReply(String content, List<ToolCall> toolCalls, ModelUsage usage) {

    public ModelReply {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        usage = usage == null ? ModelUsage.UNKNOWN : usage;
    }
}