package com.procuremate.ai.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * 异常解释请求（docs/03 3.11 {@code POST /ai/anomaly/explain}，T5.3）。
 *
 * <p>{@code type} 取值：{@code DELAY}（refId=采购订单 id）、{@code PRICE_DEVIATION}
 * （refId=报价单 id）、{@code MATCH_DIFF}（refId=发票 id）。
 */
public record AnomalyExplainRequest(
        @NotBlank(message = "type 不能为空") String type,
        @NotNull(message = "refId 不能为空")
        @Positive(message = "refId 必须为正数") Long refId) {
}
