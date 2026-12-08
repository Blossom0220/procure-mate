package com.procuremate.sourcing.api.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.procuremate.common.api.MoneySerializer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 比价表（docs/03 3.6 {@code GET /sourcing/rfqs/{id}/comparison}）。
 *
 * <p>{@code aiRecommendation} 在 S1 恒为 {@code null}（AI 推荐属于 S5），保留字段是为了
 * 让前端按最终契约开发，不必等 S5 再改结构。
 *
 * <p>{@code score / onTimeRate / qualityRate} 是字符串：契约里就是 {@code "92.5"} 这种形式，
 * 且比率要避免 {@code 0.9600} 与 {@code 0.96} 的展示差异。
 */
public record ComparisonView(
        Long rfqId,
        List<ItemComparison> items,
        AiRecommendation aiRecommendation) {

    public record ItemComparison(
            String itemCode,
            String itemName,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal qty,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal bestPrice,
            List<QuoteComparison> quotes) {
    }

    public record QuoteComparison(
            String supplierCode,
            String supplierName,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal unitPrice,
            Integer leadTimeDays,
            LocalDate validUntil,
            String score,
            String onTimeRate,
            String qualityRate,
            boolean isRecommended) {
    }

    /** S5 才由模型填充；S1 恒为 null。 */
    public record AiRecommendation(String supplierCode, String reason, String risk,
                                   ScoreDetail scoreDetail) {
    }

    public record ScoreDetail(String price, String delivery, String quality, String weighted) {
    }
}
