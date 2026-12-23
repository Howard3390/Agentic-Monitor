package com.agentic.monitor.model;

import java.util.List;

/** 单轮模型调用输入：消息、本轮可见工具（技能快照决定）与轮次。 */
public record ModelRequest(List<ChatMessage> messages, List<ToolSpec> tools, int round) {
}