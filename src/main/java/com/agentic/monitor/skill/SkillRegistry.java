package com.agentic.monitor.skill;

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
 * 内置诊断技能：只按固定白名单从 classpath 读取，绝不按用户输入拼接文件路径。
 */
@Component
public class SkillRegistry {

    public static final String SNMP_DIAGNOSIS = "snmp-diagnosis";
    public static final String MYSQL_DIAGNOSIS = "mysql-diagnosis";
    public static final Set<String> NAMES = Set.of(SNMP_DIAGNOSIS, MYSQL_DIAGNOSIS);
    private static final List<String> ORDERED_NAMES = List.of(SNMP_DIAGNOSIS, MYSQL_DIAGNOSIS);

    private final Map<String, String> skills;

    public SkillRegistry() {
        Map<String, String> loaded = new LinkedHashMap<>();
        for (String name : ORDERED_NAMES) {
            loaded.put(name, load(name));
        }
        this.skills = Map.copyOf(loaded);
    }

    private static String load(String name) {
        // 固定白名单映射到固定资源路径，模型/用户输入不参与路径拼接。
        String resource = switch (name) {
            case SNMP_DIAGNOSIS -> "skills/snmp-diagnosis/SKILL.md";
            case MYSQL_DIAGNOSIS -> "skills/mysql-diagnosis/SKILL.md";
            default -> throw new IllegalArgumentException("未知技能");
        };
        try {
            return new ClassPathResource(resource).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("内置技能缺失: " + name);
        }
    }

    public Optional<String> find(String name) {
        if (name == null || !NAMES.contains(name)) {
            return Optional.empty();
        }
        return Optional.ofNullable(skills.get(name));
    }

    public String require(String name) {
        return find(name).orElseThrow(() -> new IllegalArgumentException("未知技能"));
    }
}