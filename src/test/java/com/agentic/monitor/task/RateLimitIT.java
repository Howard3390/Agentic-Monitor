package com.agentic.monitor.task;

import com.agentic.monitor.support.ApiClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 每资产请求频率限制：直接探测返回 429，模型工具返回结构化 probe 错误，且被拒请求不写入观测。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:it_rate;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "app.demo.probe-delay-ms=0",
        "app.demo.model-delay-ms=0",
        "app.demo.snmp-sample-window-ms=5",
        "app.demo.slow-probe-delay-ms=300",
        "app.limits.per-asset-requests-per-minute=2",
        "app.limits.per-asset-concurrency=1"
})
@ActiveProfiles("demo")
class RateLimitIT {

    @LocalServerPort
    int port;

    @Test
    @SuppressWarnings("unchecked")
    void perAssetRateLimitReturns429AndStructuredToolError() throws Exception {
        ApiClient api = new ApiClient(port);
        // 同一资产每分钟只允许 2 次探针
        ApiClient.HttpResult first = api.post("/api/assets/example-fallback/probes/snmp", null);
        assertEquals(200, first.status());
        assertEquals(true, first.json().get("ok"));
        ApiClient.HttpResult second = api.post("/api/assets/example-fallback/probes/snmp", null);
        assertEquals(200, second.status());

        ApiClient.HttpResult third = api.post("/api/assets/example-fallback/probes/snmp", null);
        assertEquals(429, third.status());
        assertEquals("rate_limited", third.json().get("errorCode"));
        assertTrue(String.valueOf(third.json().get("message")).contains("次/分钟"));

        // 模型工具路径：check_snmp 被限流时返回结构化失败结果，任务本身仍给出明确说明
        String taskId = api.submit("检查 example-fallback 的 CPU 情况", null);
        Map<String, Object> task = api.waitTerminal(taskId, 8000);
        assertEquals("SUCCESS", task.get("status"));
        String answer = String.valueOf(task.get("answer"));
        assertTrue(answer.contains("rate_limited"));
        assertTrue(answer.contains("采集失败"));
        List<Map<String, Object>> events = (List<Map<String, Object>>) task.get("events");
        List<String> types = events.stream().map(event -> String.valueOf(event.get("type"))).toList();
        assertTrue(types.contains("tool.failed"));
        Map<String, Object> failedEvent = events.stream()
                .filter(event -> "tool.failed".equals(event.get("type"))).findFirst().orElseThrow();
        Map<String, Object> detail = (Map<String, Object>) failedEvent.get("detail");
        assertEquals("rate_limited", detail.get("error_code"));

        // 被限流的请求不写入观测：仍只有前两次成功的直接探测记录
        ApiClient.HttpResult history = api.get("/api/assets/example-fallback/observations?kind=snmp");
        List<Map<String, Object>> saved = history.list("observations");
        assertEquals(2, saved.size());
        assertTrue(saved.stream().allMatch(item -> "DIRECT".equals(item.get("source"))));

        // 限流按资产隔离：其他资产不受影响
        ApiClient.HttpResult otherAsset = api.post("/api/assets/example-linux/probes/snmp", null);
        assertEquals(200, otherAsset.status());
        assertEquals(true, otherAsset.json().get("ok"));
    }
}