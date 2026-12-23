package com.agentic.monitor.model;

/** 只读工具定义：JSON Schema 与可选的前置技能。 */
public record ToolSpec(String name, String description, String inputSchemaJson, String requiredSkill) {

    public boolean requiresSkill() {
        return requiredSkill != null;
    }
}