package com.agentic.monitor.model;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * 把现有的脚本化模型逻辑（{@link ModelRequest} → {@link ModelReply}）适配为 AgentScope 的
 * {@link Model}，供 ReActAgent 调用。demo 与测试共用该适配器，不访问任何外部模型服务。
 */
public class AgentScopeScriptedModel implements Model {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final Function<ModelRequest, ModelReply> core;
    private final String modelName;
    private final AtomicInteger callCounter = new AtomicInteger();

    /**
     * @param core      脚本化模型核心（输入 ModelRequest，返回 ModelReply）
     * @param modelName AgentScope 模型名称
     */
    public AgentScopeScriptedModel(Function<ModelRequest, ModelReply> core, String modelName) {
        this.core = core;
        this.modelName = modelName;
    }

    @Override
    public String getModelName() {
        return modelName;
    }

    @Override
    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        return Flux.defer(() -> {
            int round = callCounter.incrementAndGet();
            ModelRequest request = new ModelRequest(toChatMessages(messages), toToolSpecs(tools), round);
            ModelReply reply = core.apply(request);
            if (reply == null) {
                throw new ModelException("invalid_model_protocol", "模型 API 返回格式不正确");
            }
            return Flux.just(toChatResponse(reply));
        });
    }

    /** AgentScope Msg 列表 → 现有内部 ChatMessage 列表（保留 tool_call_id 对应关系）。 */
    public static List<ChatMessage> toChatMessages(List<Msg> messages) {
        List<ChatMessage> result = new ArrayList<>();
        if (messages == null) {
            return result;
        }
        for (Msg message : messages) {
            if (message == null || message.getRole() == null) {
                continue;
            }
            MsgRole role = message.getRole();
            if (role == MsgRole.SYSTEM) {
                result.add(new ChatMessage.SystemMessage(joinText(message.getContent())));
            } else if (role == MsgRole.USER) {
                result.add(new ChatMessage.UserMessage(joinText(message.getContent())));
            } else if (role == MsgRole.ASSISTANT) {
                String text = joinText(message.getContent());
                List<ToolCall> calls = new ArrayList<>();
                for (ToolUseBlock use : message.getContentBlocks(ToolUseBlock.class)) {
                    String arguments = use.getContent();
                    if (arguments == null) {
                        arguments = writeJson(use.getInput() == null ? Map.of() : use.getInput());
                    }
                    calls.add(new ToolCall(use.getId(), use.getName(), arguments));
                }
                result.add(new ChatMessage.AssistantMessage(text.isBlank() ? null : text, calls));
            } else if (role == MsgRole.TOOL) {
                List<ToolResultBlock> blocks = message.getContentBlocks(ToolResultBlock.class);
                if (blocks.isEmpty()) {
                    result.add(new ChatMessage.ToolMessage(null, message.getName(), joinText(message.getContent())));
                } else {
                    for (ToolResultBlock block : blocks) {
                        result.add(new ChatMessage.ToolMessage(block.getId(), block.getName(),
                                joinText(block.getOutput())));
                    }
                }
            }
        }
        return result;
    }

    /** AgentScope ToolSchema 列表 → 现有内部 ToolSpec 列表（JSON Schema 原样透传）。 */
    public static List<ToolSpec> toToolSpecs(List<ToolSchema> tools) {
        List<ToolSpec> result = new ArrayList<>();
        if (tools == null) {
            return result;
        }
        for (ToolSchema schema : tools) {
            String parameters = writeJson(schema.getParameters() == null ? Map.of() : schema.getParameters());
            result.add(new ToolSpec(schema.getName(), schema.getDescription(), parameters, null));
        }
        return result;
    }

    /** ModelReply → AgentScope ChatResponse（文本块 + 工具调用块 + 用量）。 */
    public static ChatResponse toChatResponse(ModelReply reply) {
        List<ContentBlock> blocks = new ArrayList<>();
        if (reply.content() != null && !reply.content().isEmpty()) {
            blocks.add(TextBlock.builder().text(reply.content()).build());
        }
        for (ToolCall call : reply.toolCalls()) {
            blocks.add(ToolUseBlock.builder()
                    .id(call.id())
                    .name(call.name())
                    .input(parseArguments(call.arguments()))
                    .content(call.arguments() == null ? "{}" : call.arguments())
                    .build());
        }
        if (blocks.isEmpty()) {
            blocks.add(TextBlock.builder().text("").build());
        }
        ChatResponse.Builder builder = ChatResponse.builder()
                .id(UUID.randomUUID().toString())
                .content(blocks);
        ModelUsage usage = reply.usage();
        if (usage != null && usage.known()) {
            builder.usage(ChatUsage.builder()
                    .inputTokens(usage.prompt())
                    .outputTokens(usage.completion())
                    .time(0.0)
                    .build());
        }
        return builder.build();
    }

    private static String joinText(List<ContentBlock> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (ContentBlock block : blocks) {
            if (block instanceof TextBlock textBlock && textBlock.getText() != null) {
                builder.append(textBlock.getText());
            }
        }
        return builder.toString();
    }

    private static Map<String, Object> parseArguments(String arguments) {
        if (arguments == null || arguments.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            LinkedHashMap<String, Object> parsed = MAPPER.readValue(arguments, MAP_TYPE);
            return parsed == null ? new LinkedHashMap<>() : parsed;
        } catch (Exception ex) {
            return new LinkedHashMap<>();
        }
    }

    private static String writeJson(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception ex) {
            return "{}";
        }
    }
}