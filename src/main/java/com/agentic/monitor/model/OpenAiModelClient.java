package com.agentic.monitor.model;

import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.extensions.model.openai.OpenAIChatModel;

import java.time.Duration;

/**
 * live 模式模型客户端：通过 AgentScope 的 {@link OpenAIChatModel} 接入
 * OpenAI Chat Completions 兼容接口（非流式，由 ReActAgent 驱动多轮决策）。
 *
 * <p>沿用旧配置项 MODEL_BASE_URL / MODEL_NAME / MODEL_API_KEY，并兼容三种常见的
 * MODEL_BASE_URL 写法：仅域名（自动补 /v1/chat/completions）、带版本前缀（如 /api/v1）、
 * 或完整的 /chat/completions 接口路径，避免重复拼接。</p>
 */
public class OpenAiModelClient implements ModelClient {

    /** 模型层执行配置：单次尝试（不重试），避免额外模型请求；单轮超时由任务中间件按配置与剩余时间控制。 */
    private static final Duration MODEL_LAYER_TIMEOUT = Duration.ofSeconds(120);

    private final Model model;
    private final String modelName;
    private final String baseUrl;
    private final String endpointPath;

    private OpenAiModelClient(Model model, String modelName, String baseUrl, String endpointPath) {
        this.model = model;
        this.modelName = modelName;
        this.baseUrl = baseUrl;
        this.endpointPath = endpointPath;
    }

    /** 归一化后的接入点：baseUrl 交给 AgentScope 客户端，endpointPath 为 null 时使用默认 /v1/chat/completions。 */
    public record ResolvedEndpoint(String baseUrl, String endpointPath) {
    }

    /**
     * 解析 MODEL_BASE_URL：
     * <ul>
     *   <li>{@code https://api.example.com} → base 不变，默认 /v1/chat/completions</li>
     *   <li>{@code https://api.example.com/v1}（或 /api/v1 等版本路径）→ base 不变，客户端自动对齐路径</li>
     *   <li>{@code https://api.example.com/v1/chat/completions} → base 为去掉 /chat/completions 的地址</li>
     *   <li>{@code https://api.example.com/api/chat/completions}（无版本路径）→ 显式 endpointPath=/chat/completions</li>
     * </ul>
     */
    public static ResolvedEndpoint resolveEndpoint(String rawBaseUrl) {
        String url = rawBaseUrl == null ? "" : rawBaseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        String suffix = "/chat/completions";
        if (url.endsWith(suffix)) {
            String base = url.substring(0, url.length() - suffix.length());
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            String path = pathOf(base);
            if (path.matches(".*/v\\d+")) {
                // base 已带版本路径：AgentScope OpenAIClient 会把 /v1/chat/completions 对齐为 <base>/chat/completions
                return new ResolvedEndpoint(base, null);
            }
            return new ResolvedEndpoint(base, suffix);
        }
        return new ResolvedEndpoint(url, null);
    }

    /** 兼容旧口径的 baseUrl 展示/比较：去掉末尾的 /chat/completions 与版本路径段（如 /v1）。 */
    public static String normalizeBaseUrl(String rawBaseUrl) {
        String base = resolveEndpoint(rawBaseUrl).baseUrl();
        String path = pathOf(base);
        if (path.matches(".*/v\\d+")) {
            int cut = path.lastIndexOf('/');
            return base.substring(0, base.length() - path.length() + cut);
        }
        return base;
    }

    private static String pathOf(String url) {
        int scheme = url.indexOf("://");
        if (scheme < 0) {
            return url;
        }
        int slash = url.indexOf('/', scheme + 3);
        return slash < 0 ? "" : url.substring(slash);
    }

    /** 创建 live 模型客户端：使用 AgentScope OpenAIChatModel（非流式、单次尝试）。 */
    public static OpenAiModelClient create(String apiKey, String rawBaseUrl, String modelName) {
        ResolvedEndpoint endpoint = resolveEndpoint(rawBaseUrl);
        GenerateOptions defaults = GenerateOptions.builder()
                .executionConfig(ExecutionConfig.builder()
                        .timeout(MODEL_LAYER_TIMEOUT)
                        .maxAttempts(1)
                        .build())
                .build();
        OpenAIChatModel.Builder builder = OpenAIChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .baseUrl(endpoint.baseUrl())
                .stream(false)
                .generateOptions(defaults);
        if (endpoint.endpointPath() != null) {
            builder.endpointPath(endpoint.endpointPath());
        }
        return new OpenAiModelClient(builder.build(), modelName, endpoint.baseUrl(), endpoint.endpointPath());
    }

    @Override
    public String name() {
        return modelName;
    }

    @Override
    public boolean demo() {
        return false;
    }

    @Override
    public Model model() {
        return model;
    }

    public String baseUrl() {
        return baseUrl;
    }

    public String endpointPath() {
        return endpointPath;
    }
}