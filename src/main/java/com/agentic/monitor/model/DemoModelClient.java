package com.agentic.monitor.model;

import io.agentscope.core.model.Model;

/** demo 模式模型客户端：脚本化假模型经适配器交给 AgentScope ReActAgent 调用。 */
public class DemoModelClient implements ModelClient {

    public static final String MODEL_NAME = ScriptedDemoModel.MODEL_NAME;

    private final Model model;

    public DemoModelClient(ScriptedDemoModel scriptedModel) {
        this.model = new AgentScopeScriptedModel(scriptedModel::complete, MODEL_NAME);
    }

    @Override
    public String name() {
        return MODEL_NAME;
    }

    @Override
    public boolean demo() {
        return true;
    }

    @Override
    public Model model() {
        return model;
    }
}