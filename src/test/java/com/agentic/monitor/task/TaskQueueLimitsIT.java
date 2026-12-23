package com.agentic.monitor.task;

import com.agentic.monitor.support.ApiClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 有界线程池与有界排队：队列满返回 429、排队中取消、取消后释放会话与配额。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:it_queue;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "app.demo.probe-delay-ms=0",
        "app.demo.model-delay-ms=0",
        "app.demo.snmp-sample-window-ms=5",
        "app.demo.slow-probe-delay-ms=700",
        "app.limits.max-concurrent-tasks=1",
        "app.limits.queue-capacity=1",
        "app.limits.per-asset-requests-per-minute=100"
})
@ActiveProfiles("demo")
class TaskQueueLimitsIT {

    @LocalServerPort
    int port;

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> events(Map<String, Object> task) {
        return (List<Map<String, Object>>) task.get("events");
    }

    @Test
    void queueFullIsRejectedWith429QueuedTaskCanBeCancelledAndRunningTaskCompletes() throws Exception {
        ApiClient api = new ApiClient(port);
        String taskA = api.submit("对 example-slow 做全面综合检查", "queue-session-a");
        Thread.sleep(100);
        ApiClient.HttpResult acceptedB = api.post("/api/tasks",
                Map.of("question", "对 example-slow 做全面综合检查", "sessionId", "queue-session-b"));
        assertEquals(202, acceptedB.status());
        String taskB = String.valueOf(acceptedB.json().get("taskId"));
        assertEquals("QUEUED", acceptedB.json().get("status"));

        // 唯一的工作线程在运行 A，队列中已有 B：C 必须被拒绝而不是无限排队
        ApiClient.HttpResult rejectedC = api.post("/api/tasks",
                Map.of("question", "检查示例主机的 MySQL 连接情况", "sessionId", "queue-session-c"));
        assertEquals(429, rejectedC.status());
        assertEquals("queue_full", rejectedC.json().get("errorCode"));
        assertNotNull(rejectedC.json().get("taskId"));
        String taskC = String.valueOf(rejectedC.json().get("taskId"));
        Map<String, Object> cView = api.getTask(taskC);
        assertEquals("FAILED", cView.get("status"));
        assertEquals("queue_full", cView.get("errorCode"));

        // 排队中的任务可取消，重复取消幂等
        ApiClient.HttpResult cancelB = api.post("/api/tasks/" + taskB + "/cancel", null);
        assertEquals(200, cancelB.status());
        assertEquals("CANCELLED", cancelB.json().get("status"));
        assertEquals("CANCELLED", api.post("/api/tasks/" + taskB + "/cancel", null).json().get("status"));
        Thread.sleep(250);
        assertEquals("CANCELLED", api.getTask(taskB).get("status"));
        assertEquals(List.of("task.finished"), events(api.getTask(taskB)).stream()
                .map(event -> event.get("type")).toList());

        // A 正常完成：六轮模型调用（两个技能 + 三次检查 + 最终回答）
        Map<String, Object> aView = api.waitTerminal(taskA);
        assertEquals("SUCCESS", aView.get("status"));
        @SuppressWarnings("unchecked")
        Map<String, Object> stats = (Map<String, Object>) aView.get("stats");
        assertEquals(6, ((Number) stats.get("rounds")).intValue());
        assertEquals(5, ((Number) stats.get("toolCallCount")).intValue());
        String answer = String.valueOf(aView.get("answer"));
        assertTrue(answer.contains("SNMP"));
        assertTrue(answer.contains("probe_timeout"));
        assertTrue(answer.contains("MySQL"));
        List<Map<String, Object>> aEvents = events(aView);
        long previous = 0;
        for (Map<String, Object> event : aEvents) {
            long seq = ((Number) event.get("seq")).longValue();
            assertEquals(previous + 1, seq, "事件序号应连续递增");
            previous = seq;
        }
        assertEquals("task.finished", aEvents.get(aEvents.size() - 1).get("type"));

        // B 的会话在取消后已释放，可再次提交并成功完成
        Map<String, Object> dTask = Map.of("question", "检查示例主机的 MySQL 连接情况", "sessionId", "queue-session-b");
        ApiClient.HttpResult acceptedD = api.post("/api/tasks", dTask);
        assertEquals(202, acceptedD.status());
        Map<String, Object> dView = api.waitTerminal(String.valueOf(acceptedD.json().get("taskId")));
        assertEquals("SUCCESS", dView.get("status"));
        assertTrue(String.valueOf(dView.get("answer")).contains("94.04%"));
    }
}