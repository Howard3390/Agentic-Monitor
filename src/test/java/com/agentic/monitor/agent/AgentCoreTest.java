package com.agentic.monitor.agent;

import com.agentic.monitor.model.ChatMessage;
import com.agentic.monitor.model.ModelReply;
import com.agentic.monitor.model.ModelRequest;
import com.agentic.monitor.model.ModelUsage;
import com.agentic.monitor.model.ToolCall;
import com.agentic.monitor.support.AgentHarness;
import com.agentic.monitor.support.ScriptedTestModel;
import com.agentic.monitor.task.ToolCallRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.agentic.monitor.support.ScriptedTestModel.answer;
import static com.agentic.monitor.support.ScriptedTestModel.asMap;
import static com.agentic.monitor.support.ScriptedTestModel.toolCall;
import static com.agentic.monitor.support.ScriptedTestModel.toolCalls;
import static com.agentic.monitor.support.ScriptedTestModel.toolNames;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentCoreTest {

    private AgentHarness harness;

    @BeforeEach
    void setUp() {
        harness = new AgentHarness();
    }

    @AfterEach
    void tearDown() {
        harness.close();
    }

    private static String toolContent(ModelRequest request, int index) {
        ChatMessage message = request.messages().get(index);
        assertTrue(message instanceof ChatMessage.ToolMessage, "message " + index + " should be a tool message");
        return ((ChatMessage.ToolMessage) message).content();
    }

    @Test
    void mysqlSkillLoadsBeforeMysqlProbe() {
        harness.model.reply(toolCall("1", "load_skill", "{\"name\":\"mysql-diagnosis\"}"))
                .reply(toolCall("2", "check_mysql", "{\"asset\":\"example-linux\"}"))
                .reply(answer("MySQL 查询完成。"));
        AgentHarness.Run run = harness.newRun();
        String result = harness.ask("查看 MySQL 状态", run);

        assertEquals("MySQL 查询完成。", result);
        assertEquals(List.of("mysql:example-linux"), harness.probeCalls);
        assertEquals(3, harness.model.requests.size());

        ModelRequest first = harness.model.requests.get(0);
        String systemPrompt = ((ChatMessage.SystemMessage) first.messages().get(0)).content();
        assertTrue(systemPrompt.contains("mysql-diagnosis"));
        assertTrue(systemPrompt.contains("snmp-diagnosis"));
        assertFalse(systemPrompt.contains("## 日常巡检"));
        assertFalse(toolNames(first).contains("check_mysql"), "未加载技能时不应向模型暴露 check_mysql");
        assertTrue(toolNames(first).contains("load_skill"));
        assertFalse(toolNames(first).contains("check_snmp"), "未加载 snmp-diagnosis 时也不暴露 check_snmp");
        assertTrue(toolNames(first).contains("check_docker"));
        assertTrue(toolNames(first).contains("observation_history"));
        assertTrue(toolNames(harness.model.requests.get(1)).contains("check_mysql"));

        Map<String, Object> skillResult = asMap(toolContent(harness.model.requests.get(1), 3));
        assertEquals("mysql-diagnosis", skillResult.get("name"));
        assertTrue(String.valueOf(skillResult.get("instructions")).contains("## 日常巡检"));
    }

    @Test
    void sameRoundLoadSkillAndCheckMysqlOnlyLoadsSkill() {
        harness.model.reply(toolCalls(
                        new ToolCall("1", "load_skill", "{\"name\":\"mysql-diagnosis\"}"),
                        new ToolCall("2", "check_mysql", "{\"asset\":\"example-linux\"}")))
                .reply(answer("需要下一轮查询。"));
        AgentHarness.Run run = harness.newRun();
        String result = harness.ask("查看 MySQL 状态", run);

        assertEquals("需要下一轮查询。", result);
        assertTrue(harness.probeCalls.isEmpty(), "同轮加载技能后立即检查必须被拒绝，不得发起探针");
        ModelRequest next = harness.model.requests.get(1);
        Map<String, Object> skillResult = asMap(toolContent(next, 3));
        assertEquals("mysql-diagnosis", skillResult.get("name"));
        Map<String, Object> error = asMap(toolContent(next, 4));
        assertTrue(String.valueOf(error.get("error")).contains("请先调用 load_skill"));
        assertTrue(String.valueOf(error.get("error")).contains("下一轮再调用 check_mysql"));
        List<String> events = AgentHarness.eventTypes(run.runtime());
        assertTrue(events.contains("skill.loaded"));
        assertTrue(events.contains("tool.failed"));
        assertEquals(List.of("FAILED"), harness.toolCalls.findByTaskId(run.runtime().taskId()).stream()
                .filter(record -> record.callId().equals("2")).map(ToolCallRecord::status).toList());
    }

    @Test
    void nextRoundAllowsCheckAfterSkillLoad() {
        harness.model.reply(toolCalls(
                        new ToolCall("1", "load_skill", "{\"name\":\"mysql-diagnosis\"}"),
                        new ToolCall("2", "check_mysql", "{\"asset\":\"example-linux\"}")))
                .reply(toolCall("3", "check_mysql", "{\"asset\":\"example-linux\"}"))
                .reply(answer("已查询。"));
        AgentHarness.Run run = harness.newRun();
        harness.ask("查看 MySQL 状态", run);
        assertEquals(List.of("mysql:example-linux"), harness.probeCalls);
        ModelRequest third = harness.model.requests.get(2);
        Map<String, Object> probeResult = asMap(toolContent(third, 6));
        assertEquals(true, probeResult.get("ok"));
        assertEquals("5.7.44", probeResult.get("version"));
        assertEquals("Linux 主机（示例）", probeResult.get("display_name"));
        // 结果已转换为 *_size 文本，不再包含 *_gib
        assertEquals("536.9 MB", probeResult.get("innodb_buffer_pool_data_size"));
        assertFalse(probeResult.containsKey("innodb_buffer_pool_data_gib"));
        assertNotNull(probeResult.get("checked_at"));
    }

    @Test
    void newQuestionResetsSkillAuthorization() {
        harness.model.reply(toolCall("a1", "load_skill", "{\"name\":\"snmp-diagnosis\"}"))
                .reply(toolCall("a2", "check_snmp", "{\"asset\":\"example-linux\"}"))
                .reply(answer("第一次完成"));
        AgentHarness.Run firstRun = harness.newRun();
        assertEquals("第一次完成", harness.ask("主机情况怎么样？", firstRun));
        assertEquals(List.of("snmp:example-linux"), harness.probeCalls);

        // 第二个问题：模型直接请求 check_snmp（越权）→ 被拒绝；之后重新加载技能才可执行
        harness.model.reply(toolCall("b1", "check_snmp", "{\"asset\":\"example-linux\"}"))
                .reply(toolCall("b2", "load_skill", "{\"name\":\"snmp-diagnosis\"}"))
                .reply(toolCall("b3", "check_snmp", "{\"asset\":\"example-linux\"}"))
                .reply(answer("第二次完成"));
        AgentHarness.Run secondRun = harness.newRun();
        assertEquals("第二次完成", harness.ask("再查一次主机情况", secondRun));
        assertEquals(List.of("snmp:example-linux", "snmp:example-linux"), harness.probeCalls);

        ModelRequest secondQuestionFirstRound = harness.model.requests.get(3);
        assertFalse(toolNames(secondQuestionFirstRound).contains("check_snmp"),
                "新问题开始时技能授权从空开始");
        Map<String, Object> rejected = asMap(toolContent(harness.model.requests.get(4), 3));
        assertTrue(String.valueOf(rejected.get("error")).contains("请先调用 load_skill"));
    }

    @Test
    void unknownSkillIsRejectedWithoutPathTraversal() {
        harness.model.reply(toolCall("1", "load_skill", "{\"name\":\"../../.env\"}"))
                .reply(answer("好的"));
        AgentHarness.Run run = harness.newRun();
        harness.ask("读取技能", run);
        String content = toolContent(harness.model.requests.get(1), 3);
        // AgentScope Toolkit 按 JSON Schema 枚举先拒绝；无论在哪一层拒绝，都不得读取任意路径或登记技能
        assertTrue(content.contains("Parameter validation failed") || content.contains("未知技能"), content);
        assertTrue(content.contains("mysql-diagnosis"), content);
        assertFalse(content.contains("## 日常巡检"));
        assertFalse(AgentHarness.eventTypes(run.runtime()).contains("skill.loaded"));
        // schema 中的枚举也只允许两个内置技能
        ModelRequest request = harness.model.requests.get(0);
        String schema = request.tools().stream().filter(tool -> tool.name().equals("load_skill"))
                .findFirst().orElseThrow().inputSchemaJson();
        assertTrue(schema.contains("snmp-diagnosis") && schema.contains("mysql-diagnosis"));
        assertFalse(schema.contains("../"));
    }

    @Test
    void invalidToolArgumentsAndUnknownToolsAreRejectedWithCorrectableErrors() {
        harness.model.reply(toolCalls(
                        new ToolCall("c0", "delete_asset", "{}"),
                        new ToolCall("c1", "list_assets", "{\"extra\":\"x\"}"),
                        new ToolCall("c2", "load_skill", "{\"name\":123}"),
                        new ToolCall("c3", "check_snmp", "[]"),
                        new ToolCall("c4", "check_mysql", "{bad json"),
                        new ToolCall("c5", "observation_history", "{}"),
                        new ToolCall("c6", "check_docker", "{\"asset\":\"example-linux\",\"command\":\"id\"}")))
                .reply(answer("已按错误提示纠正"));
        AgentHarness.Run run = harness.newRun();
        String result = harness.ask("随便问问", run);
        assertEquals("已按错误提示纠正", result);
        assertTrue(harness.probeCalls.isEmpty(), "参数非法时不得执行任何探针");

        // Toolkit 在调用适配器前按 JSON Schema 拒绝未知工具、额外字段与类型不符，并把可纠正错误回填给模型
        ModelRequest results = harness.model.requests.get(1);
        String c0 = toolContent(results, 3);
        String c1 = toolContent(results, 4);
        String c2 = toolContent(results, 5);
        String c3 = toolContent(results, 6);
        String c4 = toolContent(results, 7);
        String c5 = toolContent(results, 8);
        String c6 = toolContent(results, 9);
        assertTrue(c0.contains("Tool not found: delete_asset") || c0.contains("未知工具"), c0);
        assertTrue(c1.contains("Parameter validation failed"), c1);
        assertTrue(c2.contains("Parameter validation failed"), c2);
        assertTrue(c3.contains("Parameter validation failed"), c3);
        assertTrue(c4.contains("validation"), c4);
        assertTrue(c5.contains("Parameter validation failed"), c5);
        assertTrue(c6.contains("Parameter validation failed"), c6);
        // 框架层 schema 校验拒绝的调用不会进入探针，也不会记为成功调用
        assertEquals(0, harness.toolCalls.findByTaskId(run.runtime().taskId()).size());
    }

    @Test
    void executorStillValidatesSemanticRulesWhenInvokedDirectly() {
        AgentHarness.Run run = harness.newRun();
        java.util.Set<String> noSkills = java.util.Set.of();
        assertError(harness.toolExecutor.execute(new ToolCall("e0", "delete_asset", "{}"), noSkills, run.ctx(), 1),
                "未知工具");
        assertError(harness.toolExecutor.execute(new ToolCall("e1", "list_assets", "{\"extra\":1}"), noSkills,
                run.ctx(), 1), "不支持的字段");
        assertError(harness.toolExecutor.execute(new ToolCall("e2", "load_skill", "{\"name\":123}"), noSkills,
                run.ctx(), 1), "必须是字符串");
        assertError(harness.toolExecutor.execute(new ToolCall("e3", "check_snmp", "[]"), noSkills, run.ctx(), 1),
                "必须是对象");
        assertError(harness.toolExecutor.execute(new ToolCall("e4", "check_mysql", "{bad json"), noSkills,
                run.ctx(), 1), "不是合法 JSON");
        assertError(harness.toolExecutor.execute(new ToolCall("e5", "observation_history", "{}"), noSkills,
                run.ctx(), 1), "缺少必需参数");
        assertError(harness.toolExecutor.execute(new ToolCall("e6", "load_skill", "{\"name\":\"../../.env\"}"),
                noSkills, run.ctx(), 1), "未知技能");
        assertError(harness.toolExecutor.execute(new ToolCall("e7", "check_mysql",
                "{\"asset\":\"example-linux\"}"), noSkills, run.ctx(), 1), "请先调用 load_skill");
        assertTrue(harness.probeCalls.isEmpty(), "校验失败时不得执行探针");
    }

    private static void assertError(ToolExecution execution, String expected) {
        assertFalse(execution.ok(), "应被拒绝: " + execution.modelContent());
        assertTrue(execution.modelContent().contains("error"), execution.modelContent());
        assertTrue(execution.modelContent().contains(expected), execution.modelContent());
    }

    @Test
    void duplicateCallIdIsExecutedAndRecordedOnce() {
        // 同一轮重复 callId：AgentScope 按调用标识收敛后只执行一次；服务端仍复用已记录结果，
        // 探针、观测记录、工具记录与事件都不重复。
        harness.model.reply(toolCalls(
                        new ToolCall("dup", "check_docker", "{\"asset\":\"example-linux\"}"),
                        new ToolCall("dup", "check_docker", "{\"asset\":\"example-linux\"}")))
                .reply(answer("完成"));
        AgentHarness.Run run = harness.newRun();
        harness.ask("Docker 情况", run);
        assertEquals(List.of("docker:example-linux"), harness.probeCalls);
        List<ToolCallRecord> records = harness.toolCalls.findByTaskId(run.runtime().taskId());
        assertEquals(1, records.size());
        assertEquals("dup", records.get(0).callId());
        assertEquals(1, run.runtime().toolCallCount.get());

        ModelRequest results = harness.model.requests.get(1);
        assertTrue(toolContent(results, 3).contains("\"ok\":true"), toolContent(results, 3));
        List<String> events = AgentHarness.eventTypes(run.runtime());
        assertEquals(1, events.stream().filter("tool.started"::equals).count());
        assertEquals(1, events.stream().filter("tool.completed"::equals).count());
    }

    @Test
    void executorReusesCachedOutcomeForDuplicateCallIds() {
        AgentHarness.Run run = harness.newRun();
        ToolCall call = new ToolCall("same-id", "check_docker", "{\"asset\":\"example-linux\"}");
        ToolExecution first = harness.toolExecutor.execute(call, java.util.Set.of(), run.ctx(), 1);
        ToolExecution second = harness.toolExecutor.execute(call, java.util.Set.of(), run.ctx(), 1);
        assertTrue(first.ok());
        assertTrue(second.ok());
        assertTrue(second.cached());
        assertEquals(first.modelContent(), second.modelContent());
        assertEquals(List.of("docker:example-linux"), harness.probeCalls);
        assertEquals(1, harness.toolCalls.findByTaskId(run.runtime().taskId()).size());
        assertEquals(1, run.runtime().toolCallCount.get());
        assertEquals(1, AgentHarness.eventTypes(run.runtime()).stream().filter("tool.started"::equals).count());
    }

    @Test
    void sixRoundLimitTerminatesExplicitly() {
        for (int index = 0; index < 6; index++) {
            harness.model.reply(toolCall("r" + index, "list_assets", "{}"));
        }
        AgentHarness.Run run = harness.newRun();
        AgentException ex = assertThrows(AgentException.class, () -> harness.ask("循环调用", run));
        assertEquals("max_rounds_exceeded", ex.getErrorCode());
        assertEquals(6, harness.model.requests.size());
    }

    @Test
    void sixRoundsCanStillSucceedOnFinalAnswer() {
        for (int index = 0; index < 5; index++) {
            harness.model.reply(toolCall("r" + index, "list_assets", "{}"));
        }
        harness.model.reply(answer("第六轮给出最终回答"));
        AgentHarness.Run run = harness.newRun();
        assertEquals("第六轮给出最终回答", harness.ask("六轮内完成", run));
        assertEquals(6, harness.model.requests.size());
    }

    @Test
    void emptyAnswerAndInvalidProtocolTerminateExplicitly() {
        harness.model.reply(answer("   "));
        AgentException empty = assertThrows(AgentException.class, () -> harness.ask("空回答", harness.newRun()));
        assertEquals("empty_answer", empty.getErrorCode());

        harness.model.reply(new ModelReply(null, List.of(new ToolCall("", "list_assets", "{}")), ModelUsage.UNKNOWN));
        AgentException invalid = assertThrows(AgentException.class, () -> harness.ask("缺 id", harness.newRun()));
        assertEquals("invalid_model_protocol", invalid.getErrorCode());

        harness.model.reply(request -> null);
        AgentException nullReply = assertThrows(AgentException.class, () -> harness.ask("空回复", harness.newRun()));
        assertEquals("invalid_model_protocol", nullReply.getErrorCode());
    }

    @Test
    void capacityIsFormattedForModelAndAnswerIsNormalized() {
        harness.snmp = asset -> {
            LinkedHashMap<String, Object> obs = AgentHarness.observation(asset, "snmp_v2c");
            @SuppressWarnings("unchecked")
            Map<String, Object> memory = (Map<String, Object>) obs.get("memory");
            memory.put("available_gib", 4.0);
            return obs;
        };
        harness.model.reply(toolCall("1", "load_skill", "{\"name\":\"snmp-diagnosis\"}"))
                .reply(toolCall("2", "check_snmp", "{\"asset\":\"example-linux\"}"))
                .reply(answer("example-linux 磁盘剩余约 3.1e-05 GiB。"));
        AgentHarness.Run run = harness.newRun();
        String result = harness.ask("磁盘还有多少空间？", run);

        ModelRequest third = harness.model.requests.get(2);
        String content = toolContent(third, 5);
        Map<String, Object> toolResult = asMap(content);
        assertEquals("4.29 GB", ((Map<?, ?>) toolResult.get("memory")).get("available_size"));
        assertEquals("0.033 MB", ((Map<?, ?>) ((List<?>) toolResult.get("disks")).get(0)).get("available_size"));
        assertFalse(content.contains("available_gib"));
        assertEquals("Linux 主机（示例） 磁盘剩余约 0.033 MB。", result);
        assertFalse(result.contains("example-linux"));
    }

    @Test
    void listAssetsFlowUsesDisplayNamesAndHidesCredentialsConfig() {
        harness.model.reply(toolCall("call_1", "list_assets", "{}"))
                .reply(answer("目前监控 example-linux（192.0.2.20）。"));
        AgentHarness.Run run = harness.newRun();
        String result = harness.ask("监控了哪些资产？", run);
        assertTrue(result.contains("192.0.2.20"));
        assertTrue(result.contains("Linux 主机（示例）"));
        assertFalse(result.contains("example-linux"));
        String content = toolContent(harness.model.requests.get(1), 3);
        assertTrue(content.contains("\"display_name\":\"Linux 主机（示例）\""));
        assertFalse(content.contains("LINUX_SNMP_COMMUNITY"));
        assertFalse(content.contains("MONITOR_MYSQL_PASSWORD"));
        assertFalse(content.contains("password_env"));
    }

    @Test
    void observationHistoryReturnsLastFiveMarkedHistorical() {
        String asset = "example-linux";
        for (int index = 0; index < 7; index++) {
            LinkedHashMap<String, Object> data = new LinkedHashMap<>();
            data.put("asset", asset);
            data.put("kind", "snmp_v2c");
            data.put("ok", true);
            data.put("checked_at", "2026-01-0" + (index + 1) + "T00:00:00Z");
            LinkedHashMap<String, Object> memory = new LinkedHashMap<>();
            memory.put("available_gib", 2.0 + index);
            data.put("memory", memory);
            harness.observations.save(new com.agentic.monitor.observation.ObservationRepository.ObservationDraft(
                    asset, "snmp_v2c", true, java.time.Instant.parse("2026-01-0" + (index + 1) + "T00:00:00Z"),
                    data, List.of(), null, null, "DIRECT", null));
        }
        harness.model.reply(toolCall("h1", "observation_history", "{\"asset\":\"example-linux\"}"))
                .reply(answer("历史对比完成"));
        AgentHarness.Run run = harness.newRun();
        assertEquals("历史对比完成", harness.ask("对比历史", run));
        Map<String, Object> result = asMap(toolContent(harness.model.requests.get(1), 3));
        assertEquals(true, result.get("historical"));
        assertEquals("Linux 主机（示例）", result.get("display_name"));
        List<?> observations = (List<?>) result.get("observations");
        assertEquals(5, observations.size());
        Map<?, ?> oldest = (Map<?, ?>) observations.get(0);
        assertEquals("2026-01-03T00:00:00Z", oldest.get("checked_at"));
        assertEquals("4.29 GB", ((Map<?, ?>) oldest.get("memory")).get("available_size"));
        Map<?, ?> newest = (Map<?, ?>) observations.get(4);
        assertEquals("8.59 GB", ((Map<?, ?>) newest.get("memory")).get("available_size"));
        assertTrue(harness.probeCalls.isEmpty(), "历史工具不得发起新采集");

        // 未知资产返回错误且不采集
        harness.model.reply(toolCall("h2", "observation_history", "{\"asset\":\"192.0.2.99\"}"))
                .reply(answer("资产不存在"));
        AgentHarness.Run second = harness.newRun();
        harness.ask("未知资产历史", second);
        Map<String, Object> error = asMap(toolContent(harness.model.requests.get(3), 3));
        assertTrue(String.valueOf(error.get("error")).contains("Asset is not in the inventory"));
    }

    @Test
    void probeFailureIsReturnedAsStructuredResultAndToolFailedEvent() {
        harness.docker = asset -> AgentHarness.failure(asset, "docker", "probe_timeout",
                "docker check failed: timeout");
        harness.model.reply(toolCall("d1", "check_docker", "{\"asset\":\"example-slow\"}"))
                .reply(request -> answer("Docker 采集失败：" + toolContent(request, 3)));
        AgentHarness.Run run = harness.newRun();
        String result = harness.ask("查看 Docker", run);
        assertTrue(result.contains("probe_timeout"));
        List<String> events = AgentHarness.eventTypes(run.runtime());
        assertTrue(events.contains("tool.failed"));
        assertFalse(events.contains("tool.completed"));
        ToolCallRecord record = harness.toolCalls.findByTaskId(run.runtime().taskId()).get(0);
        assertEquals("FAILED", record.status());
        assertEquals("probe_timeout", record.errorCode());
        assertEquals("example-slow", record.asset());
        assertEquals(1, run.runtime().observationRefs.size());
        assertEquals(false, run.runtime().observationRefs.get(0).get("ok"));
    }

    @Test
    void usageIsAccumulatedAcrossRoundsAndMarkedUnknownWhenMissing() {
        harness.model.reply(new ModelReply(null, List.of(new ToolCall("1", "list_assets", "{}")),
                        new ModelUsage(5, 3, 8)))
                .reply(answer("完成", 12, 8));
        AgentHarness.Run run = harness.newRun();
        harness.ask("资产", run);
        assertEquals(2, run.runtime().rounds.get());
        assertEquals(17L, run.runtime().promptTokens.get());
        assertEquals(11L, run.runtime().completionTokens.get());
        assertEquals(28L, run.runtime().totalTokens.get());
        assertFalse(run.runtime().usageMissing.get());

        harness.model.reply(answer("只有文本"));
        AgentHarness.Run second = harness.newRun();
        harness.ask("资产", second);
        assertEquals(1, second.runtime().rounds.get());
        assertTrue(second.runtime().usageMissing.get());
        assertEquals(0L, second.runtime().promptTokens.get());
    }

    @Test
    void systemPromptKeepsLegacyRules() {
        String prompt = harness.toolRegistry.systemPrompt();
        assertTrue(prompt.contains("不强制固定格式"));
        assertTrue(prompt.contains("mysql-diagnosis"));
        assertTrue(prompt.contains("snmp-diagnosis"));
        assertTrue(prompt.contains("每次询问当前状态都要重新查询"));
        assertFalse(prompt.contains("## 日常巡检"));
        assertEquals(6, harness.toolRegistry.allTools().size());
    }
}