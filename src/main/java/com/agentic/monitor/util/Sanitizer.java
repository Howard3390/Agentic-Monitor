package com.agentic.monitor.util;

import java.util.regex.Pattern;

/** 脱敏工具：日志、模型上下文、SSE 与 HTTP 返回前过滤敏感文本。 */
public final class Sanitizer {

    private static final Pattern BEARER = Pattern.compile("(?i)bearer\\s+[A-Za-z0-9._~+/=-]+");
    private static final Pattern PASSWORD_LIKE = Pattern.compile(
            "(?i)(password|passwd|pwd|api[_-]?key|secret|community)\\s*[=:]\\s*[^\\s,;]+");

    private Sanitizer() {
    }

    /** 把已知敏感值替换为 [redacted]，并清洗常见的凭据写法。 */
    public static String redact(String text, String... secrets) {
        if (text == null) {
            return null;
        }
        String result = text;
        if (secrets != null) {
            for (String secret : secrets) {
                if (secret != null && !secret.isEmpty()) {
                    result = result.replace(secret, "[redacted]");
                }
            }
        }
        result = BEARER.matcher(result).replaceAll("Bearer [redacted]");
        result = PASSWORD_LIKE.matcher(result).replaceAll("$1=[redacted]");
        return result;
    }

    /** 截断到指定长度，避免把超长外部内容写入事件或错误信息。 */
    public static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    /** 只保留异常类型，不输出原始异常消息（连接串、地址等可能包含敏感信息）。 */
    public static String exceptionType(Throwable throwable) {
        return throwable == null ? "Unknown" : throwable.getClass().getSimpleName();
    }
}