package com.zcrag.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ChatRequest(
        @NotBlank(message = "question 不能为空")
        @Size(max = 500, message = "问题不能超过 500 字")
        String question,
        @Size(max = 64, message = "sessionId 不合法")
        String sessionId
) {
}
