package com.agentic.monitor.support;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 集成测试用 HTTP 客户端：REST + SSE 读取，统一 UTF-8。 */
public class ApiClient {

    public record HttpResult(int status, String body, Map<String, Object> json) {
        @SuppressWarnings("unchecked")
        public Map<String, Object> map(String key) {
            return (Map<String, Object>) json.get(key);
        }

        @SuppressWarnings("unchecked")
        public List<Map<String, Object>> list(String key) {
            return (List<Map<String, Object>>) json.get(key);
        }
    }

    public record SseEvent(String type, String data, Map<String, Object> json, long arrivalMillis) {
    }

    private final String base;
    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();

    public ApiClient(int port) {
        this.base = "http://127.0.0.1:" + port;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    public HttpResult get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(15)).GET().build();
        return send(request);
    }

    public HttpResult post(String path, Object body) throws Exception {
        String json = body == null ? "" : mapper.writeValueAsString(body);
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json; charset=utf-8")
                .timeout(Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build();
        return send(request);
    }

    private HttpResult send(HttpRequest request) throws Exception {
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        Map<String, Object> json = null;
        String body = response.body();
        if (body != null && body.stripLeading().startsWith("{")) {
            try {
                json = mapper.readValue(body, new TypeReference<LinkedHashMap<String, Object>>() {
                });
            } catch (Exception ignored) {
                // 非 JSON 响应
            }
        }
        return new HttpResult(response.statusCode(), body, json);
    }

    public String submit(String question, String sessionId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("question", question);
        if (sessionId != null) {
            body.put("sessionId", sessionId);
        }
        HttpResult result = post("/api/tasks", body);
        if (result.status() != 202) {
            throw new AssertionError("expected 202 but got " + result.status() + " " + result.body());
        }
        return String.valueOf(result.json().get("taskId"));
    }

    public Map<String, Object> getTask(String taskId) throws Exception {
        HttpResult result = get("/api/tasks/" + taskId);
        if (result.status() != 200) {
            throw new AssertionError("expected 200 but got " + result.status() + " " + result.body());
        }
        return result.json();
    }

    public Map<String, Object> waitTerminal(String taskId) throws Exception {
        return waitTerminal(taskId, 15000);
    }

    public Map<String, Object> waitTerminal(String taskId, long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        Map<String, Object> task = getTask(taskId);
        while (!isTerminal(task) && System.currentTimeMillis() < deadline) {
            Thread.sleep(30);
            task = getTask(taskId);
        }
        if (!isTerminal(task)) {
            throw new AssertionError("task did not finish in time: " + task);
        }
        return task;
    }

    public static boolean isTerminal(Map<String, Object> task) {
        Object status = task.get("status");
        return "SUCCESS".equals(status) || "FAILED".equals(status)
                || "TIMEOUT".equals(status) || "CANCELLED".equals(status);
    }

    /** 读取 SSE 流直到服务端关闭；返回解析后的命名事件列表。 */
    public List<SseEvent> readSse(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Accept", "text/event-stream")
                .timeout(Duration.ofSeconds(20)).GET().build();
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        List<SseEvent> events = new ArrayList<>();
        long start = System.currentTimeMillis();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String eventType = null;
            StringBuilder data = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("event:")) {
                    eventType = line.substring("event:".length()).trim();
                } else if (line.startsWith("data:")) {
                    data.append(line.substring("data:".length()).trim());
                } else if (line.isEmpty()) {
                    if (eventType != null) {
                        Map<String, Object> json = null;
                        if (!data.isEmpty()) {
                            try {
                                json = mapper.readValue(data.toString(), new TypeReference<LinkedHashMap<String, Object>>() {
                                });
                            } catch (Exception ignored) {
                                // 忽略无法解析的事件体
                            }
                        }
                        events.add(new SseEvent(eventType, data.toString(), json,
                                System.currentTimeMillis() - start));
                    }
                    eventType = null;
                    data.setLength(0);
                }
            }
        }
        return events;
    }
}