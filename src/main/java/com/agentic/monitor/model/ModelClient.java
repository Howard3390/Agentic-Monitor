package com.agentic.monitor.model;

import io.agentscope.core.model.Model;

/**
 * 模型客户端抽象：为 AgentScope ReActAgent 提供 {@link Model} 实现。
 * demo 使用脚本化假模型的适配器，live 使用 AgentScope OpenAIChatModel。
 */
public interface ModelClient {

    /** 展示与审计使用的模型标识。 */
    String name();

    /** 是否为离线模拟模型（demo）。 */
    boolean demo();

    /** AgentScope 模型实现（由 ReActAgent 调用）。 */
    Model model();
}