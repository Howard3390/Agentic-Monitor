package com.agentic.monitor.demo;

import com.agentic.monitor.config.AppProperties;
import com.agentic.monitor.inventory.AssetConfig;
import com.agentic.monitor.probe.DockerOutputParser;
import com.agentic.monitor.probe.DockerProbe;
import com.agentic.monitor.probe.ProbeService;
import com.agentic.monitor.util.Times;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * demo Docker 探针：example-linux 返回固定容器夹具（经 DockerOutputParser 解析），
 * example-slow 模拟探针超时失败（不返回宿主机宕机结论）。
 */
public class DemoDockerProbe implements DockerProbe {

    private final AppProperties.Demo demo;

    public DemoDockerProbe(AppProperties.Demo demo) {
        this.demo = demo;
    }

    @Override
    public Map<String, Object> probe(String asset, AssetConfig config) {
        boolean slow = DemoFixtures.ASSET_SLOW.equals(asset);
        DemoSnmpProbe.sleep(slow ? demo.getSlowProbeDelayMs() : demo.getProbeDelayMs());
        if (slow) {
            LinkedHashMap<String, Object> failure = ProbeService.failure(asset, "docker", "probe_timeout",
                    "docker check failed: timeout", config.host());
            return failure;
        }
        List<Map<String, Object>> containers;
        List<Map<String, Object>> stats;
        if (DemoFixtures.ASSET_LINUX.equals(asset)) {
            containers = List.of(
                    DemoFixtures.dockerPsRow("web", "nginx:1.25", "running", "Up 3 days"),
                    DemoFixtures.dockerPsRow("api", "example/api:2.3", "running", "Up 5 hours"),
                    DemoFixtures.dockerPsRow("legacy-worker", "example/worker:1.0", "exited",
                            "Exited (0) 2 days ago"));
            stats = List.of(
                    DemoFixtures.dockerStatsRow("web", "0.15%", "48MiB / 1GiB", "4.69%", "12"),
                    DemoFixtures.dockerStatsRow("api", "2.35%", "256MiB / 512MiB", "50.00%", "28"));
        } else {
            containers = List.of();
            stats = List.of();
        }
        Map<String, Object> parsed = DockerOutputParser.build("24.0.7", containers, stats);
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("asset", asset);
        result.put("kind", "docker");
        result.put("host", config.host());
        result.put("checked_at", Times.nowIso());
        result.putAll(parsed);
        result.put("ok", true);
        return result;
    }
}