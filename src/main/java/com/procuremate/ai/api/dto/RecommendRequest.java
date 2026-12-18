package com.procuremate.ai.api.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * 比价推荐请求（docs/03 3.11 {@code POST /ai/sourcing/recommend}）。
 */
public record RecommendRequest(
        @NotNull(message = "rfqId 不能为空")
        @Positive(message = "rfqId 必须为正数")
        Long rfqId) {
}
