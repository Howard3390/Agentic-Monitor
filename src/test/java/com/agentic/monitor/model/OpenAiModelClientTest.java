package com.agentic.monitor.model;

import com.agentic.monitor.agent.AgentException;
import com.agentic.monitor.agent.ModelInvoker;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.ModelException;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.extensions.model.openai.exception.OpenAIException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用本地桩 HTTP 服务器验证 AgentScope OpenAIChatModel 的最小调用链路：
 * 请求路径归一化、模型与工具 JSON Schema 下发、tool_calls 解析、tool 结果按 tool_call_id 回填、
 * 用量提取，以及错误脱敏。全程离线，不访问外网或真实模型。
 */
class OpenAiModelClientTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Map<String, Object> LIST_ASSETS_SCHEMA = Map.of(
            "type", "object", "properties", Map.of(), "required", List.of(), "additionalProperties", false);
    private static final Map<String, Object> CHECK_MYSQL_SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of("asset", Map.of("type", "string")),
            "required", List.of("asset"),
            "additionalProperties", false);

    private HttpServer server;
    private final List<String> requestBodies = Collections.synchronizedList(new ArrayList<>());
    private final List<String> requestPaths = Collections.synchronizedList(new ArrayList<>());
    private final AtomicReference<String> nextBody = new AtomicReference<>("{}");
    private final AtomicInteger nextStatus = new AtomicInteger(200);

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requestPaths.add(exchange.getRequestURI().getPath());
            requestBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = nextBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(nextStatus.get(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private int port() {
        return server.getAddress().getPort();
    }

    private static String quote(String value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Map<String, Object> parse(String json) {
        try {
            return MAPPER.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String toolCallResponse(String id, String name, String arguments) {
        return "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1700000000,\"model\":\"test-model\","
                + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":null,\"tool_calls\":["
                + "{\"id\":\"" + id + "\",\"type\":\"function\",\"function\":{\"name\":\"" + name
                + "\",\"arguments\":" + quote(arguments) + "}}]},\"finish_reason\":\"tool_calls\"}],"
                + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5,\"total_tokens\":15}}";
    }

    private static String contentResponse(String content, boolean withUsage) {
        return "{\"id\":\"chatcmpl-2\",\"object\":\"chat.completion\",\"created\":1700000001,\"model\":\"test-model\","
                + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":" + quote(content)
                + "},\"finish_reason\":\"stop\"}]"
                + (withUsage ? ",\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":7,\"total_tokens\":27}" : "")
                + "}";
    }

    private static List<ToolSchema> toolSchemas() {
        return List.of(
                ToolSchema.builder().name("list_assets").description("列出已登记资产")
                        .parameters(LIST_ASSETS_SCHEMA).build(),
                ToolSchema.builder().name("check_mysql").description("查询 MySQL 状态")
                        .parameters(CHECK_MYSQL_SCHEMA).build());
    }

    private static Msg user(String text) {
        return Msg.builder().name("user").role(MsgRole.USER).textContent(text).build();
    }

    private static Msg system(String text) {
        return Msg.builder().name("system").role(MsgRole.SYSTEM).textContent(text).build();
    }

    @Test
    void streamReturnsToolCallsFromOpenAiCompatibleEndpoint() {
        nextBody.set(toolCallResponse("call_1", "list_assets", "{}"));
        OpenAiModelClient client = OpenAiModelClient.create("test-key", "http://127.0.0.1:" + port() + "/v1",
                "test-model");
        List<ChatResponse> chunks = client.model().stream(
                List.of(system("你是诊断助手"), user("监控了哪些资产？")), toolSchemas(), null)
                .collectList().block();

        assertNotNull(chunks);
        assertEquals(1, chunks.size());
        ChatResponse response = chunks.get(0);
        List<ToolUseBlock> toolUses = response.getContent().stream()
                .filter(block -> block instanceof ToolUseBlock).map(block -> (ToolUseBlock) block).toList();
        assertEquals(1, toolUses.size());
        assertEquals("call_1", toolUses.get(0).getId());
        assertEquals("list_assets", toolUses.get(0).getName());
        assertEquals("{}", toolUses.get(0).getContent());
        assertNotNull(response.getUsage());
        assertEquals(10, response.getUsage().getInputTokens());
        assertEquals(5, response.getUsage().getOutputTokens());
        assertEquals(15, response.getUsage().getTotalTokens());

        assertEquals("/v1/chat/completions", requestPaths.get(0));
        Map<String, Object> body = parse(requestBodies.get(0));
        assertEquals("test-model", body.get("model"));
        assertEquals(false, body.get("stream"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> messages = (List<Map<String, Object>>) body.get("messages");
        assertEquals("system", messages.get(0).get("role"));
        assertEquals("你是诊断助手", messages.get(0).get("content"));
        assertEquals("user", messages.get(1).get("role"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tools = (List<Map<String, Object>>) body.get("tools");
        assertEquals(2, tools.size());
        assertEquals("function", tools.get(0).get("type"));
        Map<?, ?> function = (Map<?, ?>) tools.get(0).get("function");
        assertEquals("list_assets", function.get("name"));
        Map<?, ?> parameters = (Map<?, ?>) function.get("parameters");
        assertEquals("object", parameters.get("type"));
        assertEquals("check_mysql", ((Map<?, ?>) tools.get(1).get("function")).get("name"));
    }

    @Test
    void toolResultHistoryIsMappedWithToolCallId() {
        nextBody.set(contentResponse("目前没有需要报告的异常。", true));
        OpenAiModelClient client = OpenAiModelClient.create("test-key", "http://127.0.0.1:" + port(),
                "test-model");
        Msg assistantTurn = Msg.builder().name("assistant").role(MsgRole.ASSISTANT)
                .content(ToolUseBlock.builder().id("call_1").name("check_mysql")
                        .input(Map.of("asset", "example-linux")).content("{\"asset\":\"example-linux\"}").build())
                .build();
        Msg toolTurn = Msg.builder().name("tool").role(MsgRole.TOOL)
                .content(ToolResultBlock.of("call_1", "check_mysql",
                        TextBlock.builder().text("{\"ok\":true}").build()))
                .build();
        List<ChatResponse> chunks = client.model().stream(
                List.of(user("检查 MySQL"), assistantTurn, toolTurn), toolSchemas(), null)
                .collectList().block();

        assertNotNull(chunks);
        ChatResponse response = chunks.get(0);
        String text = response.getContent().stream().filter(block -> block instanceof TextBlock)
                .map(block -> ((TextBlock) block).getText()).reduce("", String::concat);
        assertEquals("目前没有需要报告的异常。", text);
        ChatUsage usage = response.getUsage();
        assertNotNull(usage);
        assertEquals(20, usage.getInputTokens());
        assertEquals(7, usage.getOutputTokens());
        assertEquals(27, usage.getTotalTokens());

        assertEquals("/v1/chat/completions", requestPaths.get(0), "仅域名时自动补 /v1/chat/completions");
        Map<String, Object> body = parse(requestBodies.get(0));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sent = (List<Map<String, Object>>) body.get("messages");
        assertEquals(3, sent.size());
        assertEquals("user", sent.get(0).get("role"));
        assertEquals("assistant", sent.get(1).get("role"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> toolCalls = (List<Map<String, Object>>) sent.get(1).get("tool_calls");
        assertEquals("call_1", toolCalls.get(0).get("id"));
        Map<?, ?> function = (Map<?, ?>) toolCalls.get(0).get("function");
        assertEquals("check_mysql", function.get("name"));
        assertEquals("{\"asset\":\"example-linux\"}", function.get("arguments"));
        assertEquals("tool", sent.get(2).get("role"));
        assertEquals("call_1", sent.get(2).get("tool_call_id"));
        assertEquals("{\"ok\":true}", sent.get(2).get("content"));
    }

    @Test
    void endpointResolutionAvoidsDuplicateOrMissingV1Path() {
        // 1. 完整接口路径（带 /v1）
        OpenAiModelClient fullV1 = OpenAiModelClient.create("k",
                "http://127.0.0.1:" + port() + "/api/v1/chat/completions", "test-model");
        nextBody.set(contentResponse("ok", false));
        fullV1.model().stream(List.of(user("hi")), List.of(), null).collectList().block();
        assertEquals("/api/v1/chat/completions", requestPaths.get(requestPaths.size() - 1));

        // 2. 带前缀的版本路径
        OpenAiModelClient prefixed = OpenAiModelClient.create("k",
                "http://127.0.0.1:" + port() + "/api/v1", "test-model");
        nextBody.set(contentResponse("ok", false));
        prefixed.model().stream(List.of(user("hi")), List.of(), null).collectList().block();
        assertEquals("/api/v1/chat/completions", requestPaths.get(requestPaths.size() - 1));

        // 3. 仅域名：补 /v1/chat/completions
        OpenAiModelClient bare = OpenAiModelClient.create("k",
                "http://127.0.0.1:" + port(), "test-model");
        nextBody.set(contentResponse("ok", false));
        bare.model().stream(List.of(user("hi")), List.of(), null).collectList().block();
        assertEquals("/v1/chat/completions", requestPaths.get(requestPaths.size() - 1));

        // 4. 完整非版本接口路径：按给定路径调用
        OpenAiModelClient customPath = OpenAiModelClient.create("k",
                "http://127.0.0.1:" + port() + "/api/chat/completions", "test-model");
        nextBody.set(contentResponse("ok", false));
        customPath.model().stream(List.of(user("hi")), List.of(), null).collectList().block();
        assertEquals("/api/chat/completions", requestPaths.get(requestPaths.size() - 1));
    }

    @Test
    void baseUrlNormalizationMatchesLegacyEnvironment() {
        assertEquals("https://api.example.com", OpenAiModelClient.normalizeBaseUrl("https://api.example.com/v1"));
        assertEquals("https://api.example.com", OpenAiModelClient.normalizeBaseUrl("https://api.example.com/v1/"));
        assertEquals("https://api.example.com",
                OpenAiModelClient.normalizeBaseUrl("https://api.example.com/v1/chat/completions"));
        assertEquals("https://api.openai.com", OpenAiModelClient.normalizeBaseUrl("https://api.openai.com"));
        assertEquals("https://host/api", OpenAiModelClient.normalizeBaseUrl("https://host/api/v1"));
        assertNull(OpenAiModelClient.resolveEndpoint("https://api.example.com/v1").endpointPath());
        assertEquals("/chat/completions",
                OpenAiModelClient.resolveEndpoint("https://host/api/chat/completions").endpointPath());
        assertEquals("https://host/api",
                OpenAiModelClient.resolveEndpoint("https://host/api/chat/completions").baseUrl());
    }

    @Test
    void missingUsageIsReportedAsZeroByModelLayer() {
        nextBody.set(contentResponse("回答", false));
        OpenAiModelClient client = OpenAiModelClient.create("k", "http://127.0.0.1:" + port(), "test-model");
        ChatResponse response = client.model().stream(List.of(user("你好")), List.of(), null).blockFirst();
        assertNotNull(response);
        assertTrue(response.getUsage() == null || response.getUsage().getTotalTokens() == 0,
                "缺失用量时模型层应无有效用量，由边界统计按未知处理");
        assertFalse(client.demo());
        assertEquals("test-model", client.name());
    }

    @Test
    void httpErrorIsMappedToSanitizedSafeError() {
        nextStatus.set(401);
        nextBody.set("{\"error\":{\"message\":\"Incorrect API key provided: test-key-secret\"}}");
        OpenAiModelClient client = OpenAiModelClient.create("test-key", "http://127.0.0.1:" + port() + "/v1",
                "test-model");
        Throwable error = null;
        try {
            client.model().stream(List.of(user("你好")), List.of(), null).collectList().block();
        } catch (Throwable throwable) {
            error = throwable;
        }
        assertNotNull(error, "401 应产生错误信号");
        // AgentScope OpenAIChatModel 会把底层异常包装为 ModelException（消息含原始响应体）；
        // 业务侧统一经 ModelInvoker.translate 转为安全错误码与脱敏消息。
        assertTrue(hasStatus(error, 401), "异常链中应保留 HTTP 状态码: " + error);
        AgentException safe = ModelInvoker.translate(error, null);
        assertEquals("model_http_error", safe.getErrorCode());
        assertEquals("模型 API 返回 HTTP 401", safe.getMessage());
        assertFalse(safe.getMessage().contains("test-key-secret"));
        assertFalse(safe.getMessage().contains("Incorrect"));
    }

    @Test
    void translationOfAgentScopeExceptionsIsSanitized() {
        OpenAIException unauthorized = new OpenAIException("401 - body test-key-secret", 401, "test-key-secret");
        ModelException wrapped = new ModelException("Failed to call OpenAI API: 401 - body test-key-secret",
                unauthorized, "test-model", "openai");
        AgentException safe = ModelInvoker.translate(wrapped, null);
        assertEquals("model_http_error", safe.getErrorCode());
        assertEquals("模型 API 返回 HTTP 401", safe.getMessage());
        assertFalse(safe.getMessage().contains("test-key-secret"));

        ModelException timeout = new ModelException("Failed to call OpenAI API: timeout",
                new java.util.concurrent.TimeoutException("read timed out"), "test-model", "openai");
        assertEquals("model_timeout", ModelInvoker.translate(timeout, null).getErrorCode());

        ModelException io = new ModelException("Failed to call OpenAI API: io",
                new java.io.IOException("connection reset"), "test-model", "openai");
        assertEquals("model_connection_failed", ModelInvoker.translate(io, null).getErrorCode());
    }

    private static boolean hasStatus(Throwable error, int status) {
        Throwable current = error;
        int depth = 0;
        while (current != null && depth++ < 12) {
            if (current instanceof io.agentscope.core.model.ModelHttpException http
                    && http.getStatusCode() != null && http.getStatusCode() == status) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
