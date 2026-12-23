package com.agentic.monitor.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** POST /api/tasks 请求体：question 必填，sessionId 可选。 */
public record CreateTaskRequest(
        @NotBlank(message = "question 不能为空")
        @Size(max = 2000, message = "question 长度不能超过 2000")
        String question,
        @Pattern(regexp = "^[A-Za-z0-9_-]{1,64}$", message = "sessionId 格式不正确")
        String sessionId) {
}