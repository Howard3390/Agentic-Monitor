package com.agentic.monitor.agent;

import com.agentic.monitor.model.ToolSpec;
import com.agentic.monitor.skill.SkillRegistry;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 只读工具注册表：固定六个工具、JSON Schema 与技能前置条件。
 * 可用工具由"本轮开始前的已加载技能快照"决定，模型可见工具与服务端执行权限使用同一份快照。
 */
@Component
public class ToolRegistry {

    public static final String LIST_ASSETS = "list_assets";
    public static final String LOAD_SKILL = "load_skill";
    public static final String CHECK_SNMP = "check_snmp";
    public static final String CHECK_DOCKER = "check_docker";
    public static final String CHECK_MYSQL = "check_mysql";
    public static final String OBSERVATION_HISTORY = "observation_history";

    private static final String ASSET_SCHEMA = "{\"type\":\"object\",\"properties\":{\"asset\":"
            + "{\"type\":\"string\",\"description\":\"inventory.json 中的资产名或登记的 IP\"}},"
            + "\"required\":[\"asset\"],\"additionalProperties\":false}";

    private final Map<String, ToolSpec> tools;
    private final String systemPrompt;

    public ToolRegistry() {
        Map<String, ToolSpec> definitions = new LinkedHashMap<>();
        definitions.put(LIST_ASSETS, new ToolSpec(LIST_ASSETS,
                "列出已登记资产的名称、类型、IP、服务和说明。问监控了哪些资产时必须调用。",
                "{\"type\":\"object\",\"properties\":{},\"required\":[],\"additionalProperties\":false}", null));
        definitions.put(LOAD_SKILL, new ToolSpec(LOAD_SKILL,
                "按需读取已登记的 SNMP 或 MySQL 诊断流程。需先读取技能，再在下一轮执行对应检查。",
                "{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\","
                        + "\"enum\":[\"snmp-diagnosis\",\"mysql-diagnosis\"],\"description\":\"要读取的技能名称\"}},"
                        + "\"required\":[\"name\"],\"additionalProperties\":false}", null));
        definitions.put(CHECK_SNMP, new ToolSpec(CHECK_SNMP,
                "实时查询已登记 SNMP 主机的 CPU、内存、分区、网卡。只接受登记资产名或登记 IP，不接受任意目标或 OID。",
                ASSET_SCHEMA, SkillRegistry.SNMP_DIAGNOSIS));
        definitions.put(CHECK_DOCKER, new ToolSpec(CHECK_DOCKER,
                "通过 SSH 只读查询已登记主机的 Docker 版本、容器状态及运行容器资源使用。",
                ASSET_SCHEMA, null));
        definitions.put(CHECK_MYSQL, new ToolSpec(CHECK_MYSQL,
                "直连已登记主机的 MySQL，读取实例状态、连接数、InnoDB 指标，以及可见业务库、表、视图、估算行数和空间用量。",
                ASSET_SCHEMA, SkillRegistry.MYSQL_DIAGNOSIS));
        definitions.put(OBSERVATION_HISTORY, new ToolSpec(OBSERVATION_HISTORY,
                "读取资产最近五次已保存的观测结果，用于历史比较；不能代替当前查询。",
                ASSET_SCHEMA, null));
        this.tools = Map.copyOf(definitions);
        // 保持固定顺序的视图，保证提供给模型的工具顺序稳定
        this.orderedTools = List.copyOf(definitions.values());
        this.systemPrompt = loadSystemPrompt();
    }

    private final List<ToolSpec> orderedTools;

    private static String loadSystemPrompt() {
        try {
            ClassPathResource resource = new ClassPathResource("prompts/system-prompt.md");
            return resource.getContentAsString(StandardCharsets.UTF_8).strip();
        } catch (IOException ex) {
            throw new IllegalStateException("系统提示缺失: prompts/system-prompt.md");
        }
    }

    public String systemPrompt() {
        return systemPrompt;
    }

    public Optional<ToolSpec> find(String name) {
        return Optional.ofNullable(tools.get(name));
    }

    public List<ToolSpec> allTools() {
        return orderedTools;
    }

    /** 根据技能快照过滤模型可见工具：未加载对应技能时不暴露 check_snmp / check_mysql。 */
    public List<ToolSpec> visibleTools(Set<String> loadedSkillsSnapshot) {
        return orderedTools.stream()
                .filter(spec -> !spec.requiresSkill() || loadedSkillsSnapshot.contains(spec.requiredSkill()))
                .toList();
    }
}