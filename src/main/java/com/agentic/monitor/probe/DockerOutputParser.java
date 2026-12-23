package com.agentic.monitor.probe;

import com.agentic.monitor.util.Times;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析固定 docker 命令输出并整理为结构化观测（与旧项目 _docker_check 输出格式一致）。
 * 将纯解析逻辑独立出来，便于对输出格式、截断和单位换算做单元测试。
 */
public final class DockerOutputParser {

    public static final int DETAIL_LIMIT = 50;
    public static final int OUTPUT_LIMIT_BYTES = 200_000;

    private static final Pattern SIZE = Pattern.compile("^([\\d.]+)\\s*([KMGT]?i?B|[kMGT]?B)$");
    private static final Map<String, Double> MULTIPLIER = Map.of(
            "B", 1d,
            "kB", 1000d,
            "MB", 1000d * 1000d,
            "GB", 1000d * 1000d * 1000d,
            "TB", 1000d * 1000d * 1000d * 1000d,
            "KiB", 1024d,
            "MiB", 1024d * 1024d,
            "GiB", 1024d * 1024d * 1024d,
            "TiB", 1024d * 1024d * 1024d * 1024d);

    private DockerOutputParser() {
    }

    /** docker stats 容量文本 → GiB（二进制），无法解析返回 null。 */
    public static Double gib(String value) {
        if (value == null) {
            return null;
        }
        Matcher matcher = SIZE.matcher(value.trim());
        if (!matcher.matches()) {
            return null;
        }
        Double multiplier = MULTIPLIER.get(matcher.group(2));
        if (multiplier == null) {
            return null;
        }
        try {
            double number = Double.parseDouble(matcher.group(1));
            return Times.round(number * multiplier / (1024d * 1024d * 1024d), 3);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /**
     * 整理 Docker 观测数据。
     *
     * @param version    docker version 输出
     * @param containers docker ps -a JSON 行
     * @param stats      docker stats JSON 行
     */
    public static Map<String, Object> build(String version, List<Map<String, Object>> containers,
                                            List<Map<String, Object>> stats) {
        Map<Object, Map<String, Object>> byName = new HashMap<>();
        for (Map<String, Object> row : stats) {
            if (row != null) {
                byName.put(row.get("Name"), row);
            }
        }
        List<Map<String, Object>> result = new ArrayList<>();
        int limit = Math.min(containers.size(), DETAIL_LIMIT);
        for (int index = 0; index < limit; index++) {
            Map<String, Object> row = containers.get(index);
            String name = row.get("Names") == null ? "" : String.valueOf(row.get("Names"));
            LinkedHashMap<String, Object> item = new LinkedHashMap<>();
            item.put("name", name);
            item.put("image", row.get("Image"));
            item.put("state", row.get("State"));
            item.put("status", row.get("Status"));
            Map<String, Object> stat = byName.get(row.get("Names"));
            if (stat != null) {
                Object memUsageValue = stat.get("MemUsage");
                String memUsage = memUsageValue == null ? "" : String.valueOf(memUsageValue);
                String[] memory = memUsage.split("/", -1);
                item.put("cpu_percent", stat.get("CPUPerc"));
                item.put("memory_used_gib", memory.length > 0 ? gib(memory[0]) : null);
                item.put("memory_limit_gib", memory.length > 1 ? gib(memory[1]) : null);
                item.put("memory_percent", stat.get("MemPerc"));
                item.put("pids", stat.get("PIDs"));
            }
            result.add(item);
        }
        // running_count 统计全部容器（而不仅是前 50 条明细）。
        long runningTotal = containers.stream()
                .filter(row -> row != null && "running".equals(row.get("State")))
                .count();
        LinkedHashMap<String, Object> output = new LinkedHashMap<>();
        output.put("docker_version", version);
        output.put("container_count", containers.size());
        output.put("running_count", (int) runningTotal);
        output.put("containers", result);
        output.put("truncated", containers.size() > DETAIL_LIMIT);
        return output;
    }
}