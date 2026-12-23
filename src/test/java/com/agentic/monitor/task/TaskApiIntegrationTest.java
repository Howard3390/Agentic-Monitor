package com.agentic.monitor.task;

import com.agentic.monitor.support.ApiClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 端到端 API 回归：demo 模式离线运行真实 Spring 上下文、脚本化模型、夹具探针与 H2 持久化。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:it_api;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "app.demo.probe-delay-ms=0",
        "app.demo.model-delay-ms=0",
        "app.demo.snmp-sample-window-ms=5",
        "app.demo.slow-probe-delay-ms=600",
        "app.limits.per-asset-requests-per-minute=100"
})
@ActiveProfiles("demo")
class TaskApiIntegrationTest {

    @LocalServerPort
    int port;

    private ApiClient api;

    @BeforeEach
    void setUp() {
        api = new ApiClient(port);
    }

    private static List<String> eventTypes(Map<String, Object> task) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> events = (List<Map<String, Object>>) task.get("events");
        return events.stream().map(event -> String.valueOf(event.get("type"))).toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> events(Map<String, Object> task) {
        return (List<Map<String, Object>>) task.get("events");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        return (List<Object>) value;
    }

    private static double num(Object value) {
        return ((Number) value).doubleValue();
    }

    @Test
    void assetsAndMetaAreSanitizedAndDemoModeIsExplicit() throws Exception {
        ApiClient.HttpResult assets = api.get("/api/assets");
        assertEquals(200, assets.status());
        List<Map<String, Object>> list = assets.list("assets");
        assertEquals(3, list.size());
        assertEquals("example-linux", list.get(0).get("name"));
        assertEquals("Linux 主机（示例）", list.get(0).get("display_name"));
        assertEquals(List.of("docker", "mysql"), list.get(0).get("services"));
        assertFalse(assets.body().contains("LINUX_SNMP_COMMUNITY"));
        assertFalse(assets.body().contains("MONITOR_SSH_PASSWORD"));
        assertFalse(assets.body().contains("password_env"));

        ApiClient.HttpResult meta = api.get("/api/meta");
        assertEquals(200, meta.status());
        assertEquals("demo", meta.json().get("mode"));
        assertEquals(true, meta.json().get("demo"));
        assertEquals("demo-scripted-model", meta.json().get("model"));
    }

    @Test
    void mysqlQuestionRunsAgentStreamsEventsAndPersistsObservation() throws Exception {
        String taskId = api.submit("检查示例主机的 MySQL 连接情况", null);
        Map<String, Object> task = api.waitTerminal(taskId);

        assertEquals("SUCCESS", task.get("status"));
        assertEquals(true, task.get("demo"));
        String answer = String.valueOf(task.get("answer"));
        assertTrue(answer.contains("94.04%"));
        assertTrue(answer.contains("Linux 主机（示例）"));
        assertFalse(answer.contains("example-linux"));
        assertTrue(answer.contains("判断"));
        assertTrue(answer.contains("连接占用率较高"));
        assertTrue(answer.contains("采样时间"));
        assertFalse(answer.contains("GiB"));

        Map<String, Object> stats = map(task.get("stats"));
        assertEquals(3, ((Number) stats.get("rounds")).intValue());
        assertEquals(2, ((Number) stats.get("toolCallCount")).intValue());
        assertEquals(false, stats.get("usageKnown"));
        assertNull(stats.get("promptTokens"));
        assertNotNull(stats.get("durationMs"));

        assertEquals(List.of("task.started", "tool.started", "skill.loaded", "tool.completed",
                "tool.started", "tool.completed", "task.finished"), eventTypes(task));
        long previousSeq = 0;
        for (Map<String, Object> event : events(task)) {
            long seq = ((Number) event.get("seq")).longValue();
            assertTrue(seq > previousSeq, "events seq must strictly increase");
            previousSeq = seq;
            assertEquals(taskId, event.get("taskId"));
            assertNotNull(event.get("timestamp"));
            assertNotNull(event.get("summary"));
            assertFalse(String.valueOf(event).contains("LINUX_SNMP_COMMUNITY"));
        }
        List<Map<String, Object>> observations = (List<Map<String, Object>>) task.get("observations");
        assertEquals(1, observations.size());
        assertEquals("example-linux", observations.get(0).get("asset"));
        assertEquals("mysql", observations.get(0).get("kind"));
        assertEquals(true, observations.get(0).get("ok"));
        assertNotNull(observations.get(0).get("checked_at"));

        ApiClient.HttpResult history = api.get("/api/assets/example-linux/observations?kind=mysql&limit=20");
        assertEquals(200, history.status());
        assertEquals("Linux 主机（示例）", history.json().get("display_name"));
        List<Map<String, Object>> saved = history.list("observations");
        assertFalse(saved.isEmpty());
        Map<String, Object> latest = saved.get(saved.size() - 1);
        assertEquals("mysql", latest.get("kind"));
        assertEquals(94.04, num(latest.get("connection_usage_percent")));
        assertEquals("536.9 MB", latest.get("innodb_buffer_pool_data_size"));
        assertFalse(latest.containsKey("innodb_buffer_pool_data_gib"));
        assertEquals("AGENT", latest.get("source"));
        @SuppressWarnings("unchecked")
        Map<String, Object> status = (Map<String, Object>) latest.get("status");
        assertEquals(142L, ((Number) status.get("Threads_connected")).longValue());
    }

    @Test
    void fallbackScenarioUsesHrStorageWithWarningsAndRefreshDoesNotProbe() throws Exception {
        String taskId = api.submit("检查示例主机 example-fallback 的分区情况", null);
        Map<String, Object> task = api.waitTerminal(taskId);
        assertEquals("SUCCESS", task.get("status"));
        String answer = String.valueOf(task.get("answer"));
        assertTrue(answer.contains("hrStorage"));
        assertTrue(answer.contains("不可用"));
        assertTrue(answer.contains("Linux 主机（分区回退示例）"));
        assertTrue(answer.contains("dskTable 未配置"));

        ApiClient.HttpResult history = api.get("/api/assets/example-fallback/observations?kind=snmp");
        List<Map<String, Object>> saved = history.list("observations");
        assertEquals(1, saved.size());
        Map<String, Object> observation = saved.get(0);
        assertEquals("snmp_v2c", observation.get("kind"));
        assertEquals(true, observation.get("ok"));
        assertTrue(String.valueOf(observation.get("warnings")).contains("inode 使用率不可用"));
        Map<String, Object> disk = map(list(observation.get("disks")).get(0));
        assertEquals("/", disk.get("path"));
        assertEquals("hrStorage", disk.get("source"));
        assertNull(disk.get("inode_used_percent"));
        assertEquals("805.3 MB", disk.get("available_size"));
        assertFalse(disk.containsKey("available_gib"));
        assertEquals(5L, ((Number) map(observation.get("cpu")).get("utilization_percent")).longValue());

        // 刷新页面/重复 GET 只读历史，不产生新的采集
        int before = api.get("/api/assets/example-fallback/observations").list("observations").size();
        api.get("/api/assets");
        api.get("/api/meta");
        api.get("/api/tasks/" + taskId);
        api.get("/api/assets/example-fallback/observations?limit=5");
        int after = api.get("/api/assets/example-fallback/observations").list("observations").size();
        assertEquals(before, after, "GET 端点不得触发采集");
        assertEquals("snmp_v2c", api.get("/api/assets/example-fallback/observations").list("observations")
                .get(0).get("kind"));
    }

    @Test
    void dockerTimeoutScenarioReportsFailureWithoutHostDownInference() throws Exception {
        String taskId = api.submit("检查 example-slow 的 Docker 容器", null);
        Map<String, Object> task = api.waitTerminal(taskId);
        assertEquals("SUCCESS", task.get("status"));
        String answer = String.valueOf(task.get("answer"));
        assertTrue(answer.contains("采集失败"));
        assertTrue(answer.contains("probe_timeout"));
        assertTrue(answer.contains("不能据此判断主机宕机"));
        assertEquals(List.of("task.started", "tool.started", "tool.failed", "task.finished"), eventTypes(task));
        Map<String, Object> failedEvent = events(task).get(2);
        assertEquals("probe_timeout", map(failedEvent.get("detail")).get("error_code"));
        Map<String, Object> stats = map(task.get("stats"));
        assertEquals(1, ((Number) stats.get("toolCallCount")).intValue());
        assertEquals(2, ((Number) stats.get("rounds")).intValue());

        ApiClient.HttpResult history = api.get("/api/assets/example-slow/observations?kind=docker");
        List<Map<String, Object>> saved = history.list("observations");
        assertFalse(saved.isEmpty());
        Map<String, Object> latest = saved.get(saved.size() - 1);
        assertEquals(false, latest.get("ok"));
        assertEquals("probe_timeout", latest.get("error_code"));
        assertEquals("docker check failed: timeout", latest.get("error"));
        assertNotNull(latest.get("checked_at"));

        List<Map<String, Object>> refs = (List<Map<String, Object>>) task.get("observations");
        assertEquals(1, refs.size());
        assertEquals(false, refs.get(0).get("ok"));
        assertEquals("probe_timeout", refs.get(0).get("error_code"));
    }

    @Test
    void duplicateSessionReturns409AndCancelIsIdempotentWithStableTerminalState() throws Exception {
        String sessionId = "it-cancel-session";
        long agentSnmpBeforeCancel = api.get("/api/assets/example-slow/observations?kind=snmp")
                .list("observations").stream().filter(item -> "AGENT".equals(item.get("source"))).count();
        String slowTask = api.submit("对 example-slow 做全面综合检查", sessionId);
        Thread.sleep(120);

        ApiClient.HttpResult busy = api.post("/api/tasks",
                Map.of("question", "检查示例主机的 MySQL 连接情况", "sessionId", sessionId));
        assertEquals(409, busy.status());
        assertEquals("session_busy", busy.json().get("errorCode"));
        assertEquals(slowTask, busy.json().get("taskId"));

        ApiClient.HttpResult cancel1 = api.post("/api/tasks/" + slowTask + "/cancel", null);
        assertEquals(200, cancel1.status());
        assertEquals("CANCELLED", cancel1.json().get("status"));
        assertEquals("cancelled", cancel1.json().get("errorCode"));
        assertNull(cancel1.json().get("answer"));
        List<String> typesAfterCancel = eventTypes(cancel1.json());
        assertEquals("task.finished", typesAfterCancel.get(typesAfterCancel.size() - 1));
        assertEquals("CANCELLED", map(events(cancel1.json()).get(typesAfterCancel.size() - 1).get("detail"))
                .get("status"));
        int eventCount = events(cancel1.json()).size();

        ApiClient.HttpResult cancel2 = api.post("/api/tasks/" + slowTask + "/cancel", null);
        assertEquals(200, cancel2.status());
        assertEquals("CANCELLED", cancel2.json().get("status"));

        // 等待超过慢速探针时长：迟到的探针结果不得覆盖终态，也不得追加事件或写入观测
        Thread.sleep(900);
        Map<String, Object> after = api.getTask(slowTask);
        assertEquals("CANCELLED", after.get("status"));
        assertNull(after.get("answer"));
        assertEquals(eventCount, events(after).size(), "终态后不得再追加事件");
        assertTrue(((List<?>) after.get("observations")).isEmpty(), "已取消的探针不写入观测");
        long agentSnmpAfterCancel = api.get("/api/assets/example-slow/observations?kind=snmp")
                .list("observations").stream().filter(item -> "AGENT".equals(item.get("source"))).count();
        assertEquals(agentSnmpBeforeCancel, agentSnmpAfterCancel, "已取消的探针不得写入观测");

        // 取消后同一会话可立即发起下一次任务
        String next = api.submit("检查示例主机的 MySQL 连接情况", sessionId);
        Map<String, Object> nextTask = api.waitTerminal(next);
        assertEquals("SUCCESS", nextTask.get("status"));
        assertTrue(String.valueOf(nextTask.get("answer")).contains("94.04%"));
    }

    @Test
    void directProbeEndpointWorksWithoutLlmAndReusesValidation() throws Exception {
        ApiClient.HttpResult snmp = api.post("/api/assets/example-linux/probes/snmp", null);
        assertEquals(200, snmp.status());
        assertEquals(true, snmp.json().get("ok"));
        assertEquals("snmp_v2c", snmp.json().get("kind"));
        assertEquals("Linux 主机（示例）", snmp.json().get("display_name"));
        assertEquals(1L, ((Number) map(snmp.json().get("cpu")).get("utilization_percent")).longValue());
        assertEquals("2.15 GB", map(snmp.json().get("memory")).get("available_size"));
        assertEquals("2.15 GB", map(list(snmp.json().get("disks")).get(0)).get("available_size"));
        assertNotNull(snmp.json().get("checked_at"));

        ApiClient.HttpResult mysql = api.post("/api/assets/example-linux/probes/mysql", null);
        assertEquals(200, mysql.status());
        assertEquals(true, mysql.json().get("ok"));
        assertEquals("8.0.36", mysql.json().get("version"));
        assertEquals(94.04, num(mysql.json().get("connection_usage_percent")));
        assertEquals("536.9 MB", mysql.json().get("innodb_buffer_pool_data_size"));
        assertEquals(2L, ((Number) mysql.json().get("database_count")).longValue());
        assertEquals(4L, ((Number) mysql.json().get("table_count")).longValue());
        assertEquals(1L, ((Number) mysql.json().get("view_count")).longValue());
        assertEquals(4, list(mysql.json().get("tables")).size());
        assertFalse(mysql.json().containsKey("innodb_buffer_pool_data_gib"));

        ApiClient.HttpResult docker = api.post("/api/assets/example-linux/probes/docker", null);
        assertEquals(200, docker.status());
        assertEquals(true, docker.json().get("ok"));
        assertEquals("24.0.7", docker.json().get("docker_version"));
        assertEquals(3L, ((Number) docker.json().get("container_count")).longValue());
        assertEquals(2L, ((Number) docker.json().get("running_count")).longValue());
        Map<String, Object> container = map(list(docker.json().get("containers")).get(0));
        assertEquals("web", container.get("name"));
        assertEquals("50.47 MB", container.get("memory_used_size"));
        assertEquals("1.07 GB", container.get("memory_limit_size"));

        // 直接探测同样写入观测并标记 source=DIRECT
        ApiClient.HttpResult observations = api.get("/api/assets/example-linux/observations?kind=snmp&limit=1");
        Map<String, Object> latest = observations.list("observations").get(0);
        assertEquals("DIRECT", latest.get("source"));

        // 资产校验与服务配置校验
        assertEquals(400, api.post("/api/assets/example-fallback/probes/mysql", null).status());
        assertEquals("service_not_configured",
                api.post("/api/assets/example-fallback/probes/mysql", null).json().get("errorCode"));
        assertEquals(404, api.post("/api/assets/192.0.2.99/probes/snmp", null).status());
        assertEquals("unknown_asset", api.post("/api/assets/192.0.2.99/probes/snmp", null).json().get("errorCode"));
        assertEquals(400, api.post("/api/assets/example-linux/probes/bogus", null).status());
        assertEquals("invalid_probe_kind",
                api.post("/api/assets/example-linux/probes/bogus", null).json().get("errorCode"));
    }

    @Test
    void errorResponsesUseUnifiedFormat() throws Exception {
        ApiClient.HttpResult missingTask = api.get("/api/tasks/no-such-task");
        assertEquals(404, missingTask.status());
        assertEquals("task_not_found", missingTask.json().get("errorCode"));
        assertNotNull(missingTask.json().get("message"));

        ApiClient.HttpResult cancelMissing = api.post("/api/tasks/no-such-task/cancel", null);
        assertEquals(404, cancelMissing.status());
        assertEquals("task_not_found", cancelMissing.json().get("errorCode"));

        ApiClient.HttpResult emptyQuestion = api.post("/api/tasks", Map.of());
        assertEquals(400, emptyQuestion.status());
        assertEquals("invalid_request", emptyQuestion.json().get("errorCode"));

        Map<String, Object> blankQuestion = new LinkedHashMap<>();
        blankQuestion.put("question", "   ");
        assertEquals(400, api.post("/api/tasks", blankQuestion).status());

        Map<String, Object> badSession = new LinkedHashMap<>();
        badSession.put("question", "hello");
        badSession.put("sessionId", "bad session id with spaces");
        assertEquals(400, api.post("/api/tasks", badSession).status());

        ApiClient.HttpResult unknownAsset = api.get("/api/assets/192.0.2.99/observations");
        assertEquals(404, unknownAsset.status());
        assertEquals("unknown_asset", unknownAsset.json().get("errorCode"));

        ApiClient.HttpResult becauseKind = api.get("/api/assets/example-linux/observations?kind=bogus");
        assertEquals(400, becauseKind.status());
        assertEquals("invalid_kind", becauseKind.json().get("errorCode"));

        ApiClient.HttpResult badLimit = api.get("/api/assets/example-linux/observations?limit=0");
        assertEquals(400, badLimit.status());
        assertEquals("invalid_limit", badLimit.json().get("errorCode"));

        ApiClient.HttpResult clamped = api.get("/api/assets/example-linux/observations?limit=999");
        assertEquals(200, clamped.status());
        assertTrue(clamped.list("observations").size() <= 20);

        assertEquals(404, api.get("/api/no-such-endpoint").status());
    }

    @Test
    void sseReplaysAllEventsForFinishedTask() throws Exception {
        String taskId = api.submit("目前监控了哪些资产？", null);
        Map<String, Object> task = api.waitTerminal(taskId);
        assertEquals("SUCCESS", task.get("status"));

        List<ApiClient.SseEvent> replayed = api.readSse("/api/tasks/" + taskId + "/events");
        List<String> types = replayed.stream().map(ApiClient.SseEvent::type).toList();
        assertEquals(List.of("task.started", "tool.started", "tool.completed", "task.finished"), types);
        long previousSeq = 0;
        for (ApiClient.SseEvent event : replayed) {
            assertNotNull(event.json());
            assertEquals(taskId, event.json().get("taskId"));
            assertEquals(event.type(), event.json().get("type"));
            long seq = ((Number) event.json().get("seq")).longValue();
            assertTrue(seq > previousSeq);
            previousSeq = seq;
            assertNotNull(event.json().get("timestamp"));
            assertNotNull(event.json().get("summary"));
        }
        assertEquals(4L, previousSeq);
    }

    @Test
    void sseStreamsLiveProgressUntilCompletion() throws Exception {
        long start = System.currentTimeMillis();
        String taskId = api.submit("查看 example-slow 的 CPU 和内存", null);
        List<ApiClient.SseEvent> live = api.readSse("/api/tasks/" + taskId + "/events");
        List<String> types = live.stream().map(ApiClient.SseEvent::type).toList();
        assertEquals("task.started", types.get(0));
        assertEquals("task.finished", types.get(types.size() - 1));
        assertTrue(types.contains("tool.started"));
        assertTrue(types.contains("tool.completed"));
        assertTrue(types.contains("skill.loaded"));
        ApiClient.SseEvent first = live.get(0);
        ApiClient.SseEvent last = live.get(live.size() - 1);
        assertTrue(last.arrivalMillis() - first.arrivalMillis() >= 300,
                "慢速探针期间应能持续看到真实进度事件");
        assertTrue(System.currentTimeMillis() - start >= 500);

        Map<String, Object> task = api.getTask(taskId);
        assertEquals("SUCCESS", task.get("status"));
        assertTrue(String.valueOf(task.get("answer")).contains("使用率 10%"));
    }
}