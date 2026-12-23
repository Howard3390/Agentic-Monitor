package com.agentic.monitor.task;

import com.agentic.monitor.support.ApiClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 执行中超时：明确终态 TIMEOUT、停止后续调用、迟到结果不覆盖终态、释放探针配额与会话。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:it_timeout;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "app.demo.probe-delay-ms=0",
        "app.demo.model-delay-ms=0",
        "app.demo.snmp-sample-window-ms=5",
        "app.demo.slow-probe-delay-ms=900",
        "app.task-timeout=600ms",
        "app.limits.per-asset-requests-per-minute=100"
})
@ActiveProfiles("demo")
class TaskTimeoutIT {

    @LocalServerPort
    int port;

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> events(Map<String, Object> task) {
        return (List<Map<String, Object>>) task.get("events");
    }

    private static List<String> types(Map<String, Object> task) {
        return events(task).stream().map(event -> String.valueOf(event.get("type"))).toList();
    }

    @Test
    void runningTaskTimesOutStopsFurtherCallsAndReleasesResources() throws Exception {
        ApiClient api = new ApiClient(port);
        long start = System.currentTimeMillis();
        String taskId = api.submit("对 example-slow 做全面综合检查", "timeout-session");
        Map<String, Object> task = api.waitTerminal(taskId, 8000);
        long elapsed = System.currentTimeMillis() - start;

        assertEquals("TIMEOUT", task.get("status"));
        assertEquals("task_timeout", task.get("errorCode"));
        assertNotNull(task.get("errorMessage"));
        assertNull(task.get("answer"));
        assertTrue(elapsed >= 500 && elapsed < 2500, "超时应在配置的 600ms 左右触发，实际 " + elapsed + "ms");
        List<String> types = types(task);
        assertEquals("task.started", types.get(0));
        assertEquals("task.finished", types.get(types.size() - 1));
        assertTrue(types.contains("tool.started"), "超时前应已开始 SNMP 探针");
        // 超时后不得完成任何检查工具，也不得继续加载后续 MySQL 技能
        for (Map<String, Object> event : events(task)) {
            @SuppressWarnings("unchecked")
            Map<String, Object> detail = (Map<String, Object>) event.get("detail");
            if ("tool.completed".equals(event.get("type"))) {
                assertEquals("load_skill", detail.get("tool"), "超时后不应有检查工具完成");
            }
            if ("skill.loaded".equals(event.get("type"))) {
                assertFalse("mysql-diagnosis".equals(detail.get("skill")), "超时后不应继续加载 MySQL 技能");
            }
        }
        Map<String, Object> finished = events(task).get(events(task).size() - 1);
        @SuppressWarnings("unchecked")
        Map<String, Object> detail = (Map<String, Object>) finished.get("detail");
        assertEquals("TIMEOUT", detail.get("status"));
        assertEquals("task_timeout", detail.get("error_code"));
        int eventCount = events(task).size();

        // 等待超过原慢速探针时长：迟到的探针结果不得覆盖终态或追加事件
        Thread.sleep(700);
        Map<String, Object> after = api.getTask(taskId);
        assertEquals("TIMEOUT", after.get("status"));
        assertNull(after.get("answer"));
        assertEquals(eventCount, events(after).size());
        List<Map<String, Object>> refs = (List<Map<String, Object>>) after.get("observations");
        assertTrue(refs.stream().noneMatch(ref -> Boolean.TRUE.equals(ref.get("ok"))),
                "超时任务不应出现成功的观测引用");
        // 未成功完成的探针不得写入成功观测（若恰好在超时前触发探针自身超时，只允许保留失败记录）
        List<Map<String, Object>> saved = api.get("/api/assets/example-slow/observations?kind=snmp").list("observations");
        assertTrue(saved.stream().noneMatch(item -> "AGENT".equals(item.get("source")) && Boolean.TRUE.equals(item.get("ok"))));
        List<Map<String, Object>> mysqlSaved = api.get("/api/assets/example-slow/observations?kind=mysql").list("observations");
        assertTrue(mysqlSaved.stream().noneMatch(item -> "AGENT".equals(item.get("source"))));

        // 模拟超时的探针会留下未捕获的 interrupt 状态，需要确认线程池线程仍可继续工作
        // 探针配额（每资产并发 1）已释放：同一资产可再次直接探测成功
        ApiClient.HttpResult direct = api.post("/api/assets/example-slow/probes/snmp", null);
        assertEquals(200, direct.status());
        assertEquals(true, direct.json().get("ok"));
        assertEquals(10L, ((Number) ((Map<?, ?>) direct.json().get("cpu")).get("utilization_percent")).longValue());

        // 会话已释放：同一会话可以提交新任务并成功完成
        String next = api.submit("检查示例主机的 MySQL 连接情况", "timeout-session");
        Map<String, Object> nextTask = api.waitTerminal(next, 8000);
        assertEquals("SUCCESS", nextTask.get("status"));
        assertTrue(String.valueOf(nextTask.get("answer")).contains("94.04%"));
    }
}