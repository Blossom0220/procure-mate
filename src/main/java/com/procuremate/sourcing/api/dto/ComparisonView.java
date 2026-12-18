package com.procuremate.sourcing.api.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.procuremate.common.api.MoneySerializer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 比价表（docs/03 3.6 {@code GET /sourcing/rfqs/{id}/comparison}）。
 *
 * <p>{@code aiRecommendation} 在比价端点恒为 {@code null}（比价是只读、幂等的接口，
 * 不触发模型）；S5 的 AI 推荐走 {@code POST /ai/sourcing/recommend}（docs/03 3.11），
 * 两者共用一个响应结构。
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

    /** S5 由 {@code POST /ai/sourcing/recommend} 填充；比价端点恒为 null。 */
    public record AiRecommendation(String supplierCode, String reason, String risk,
                                   ScoreDetail scoreDetail) {
    }

    /** 规则加权分的四个分项（契约给的是数值，故用 BigDecimal 而不是字符串）。 */
    public record ScoreDetail(BigDecimal price, BigDecimal delivery, BigDecimal quality, BigDecimal weighted) {
    }
}
