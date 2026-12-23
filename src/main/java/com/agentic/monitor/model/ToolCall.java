package com.agentic.monitor.model;

/** 模型返回的工具调用请求；arguments 为原始 JSON 文本，由服务端严格校验。 */
public record ToolCall(String id, String name, String arguments) {
}