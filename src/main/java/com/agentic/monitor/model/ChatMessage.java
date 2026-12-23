package com.agentic.monitor.model;

import java.util.List;

/** 会话历史使用的对话消息模型；DiagnosticAgent 会将其转换为 AgentScope Msg 注入 ReActAgent，脚本模型经适配器转换为该类型。 */
public sealed interface ChatMessage
        permits ChatMessage.SystemMessage, ChatMessage.UserMessage,
        ChatMessage.AssistantMessage, ChatMessage.ToolMessage {

    record SystemMessage(String content) implements ChatMessage {
    }

    record UserMessage(String content) implements ChatMessage {
    }

    record AssistantMessage(String content, List<ToolCall> toolCalls) implements ChatMessage {
        public AssistantMessage {
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        }

        public AssistantMessage(String content) {
            this(content, List.of());
        }
    }

    record ToolMessage(String toolCallId, String name, String content) implements ChatMessage {
    }
}