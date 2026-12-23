package com.agentic.monitor.model;

/** 单轮模型调用的 Token 用量；任一为空或全为 0 时视为缺失（未知）。 */
public record ModelUsage(Integer promptTokens, Integer completionTokens, Integer totalTokens) {

    public static final ModelUsage UNKNOWN = new ModelUsage(null, null, null);

    public boolean known() {
        return promptTokens != null && completionTokens != null
                && (promptTokens > 0 || completionTokens > 0 || (totalTokens != null && totalTokens > 0));
    }

    public int prompt() {
        return promptTokens == null ? 0 : promptTokens;
    }

    public int completion() {
        return completionTokens == null ? 0 : completionTokens;
    }

    public int total() {
        if (totalTokens != null && totalTokens > 0) {
            return totalTokens;
        }
        return prompt() + completion();
    }
}