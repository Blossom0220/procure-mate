package com.procuremate.sourcing.api.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.procuremate.common.api.MoneySerializer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 询价单详情（docs/03 3.6 {@code GET /sourcing/rfqs/{id}}）。
 *
 * <p>一次把"受邀供应商 + 询价明细 + 已收报价 + 定标结果"全带回来，
 * 前端做询价详情页不必再拼 4 个请求。
 */
public record RfqView(
        Long id,
        String no,
        Long prId,
        String prNo,
        String status,
        LocalDateTime deadline,
        String createdBy,
        LocalDateTime createdAt,
        Integer version,
        List<String> supplierCodes,
        List<RfqLineView> lines,
        List<QuoteView> quotes,
        List<AwardView> awards) {

    public record RfqLineView(
            Integer lineNo,
            Long itemId,
            String itemCode,
            String itemName,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal qty,
            String unit) {
    }

    public record QuoteView(
            Long id,
            String supplierCode,
            String supplierName,
            String status,
            LocalDate validUntil,
            Integer leadTimeDays,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal totalAmount,
            String source,
            List<QuoteLineView> lines) {
    }

    public record QuoteLineView(
            String itemCode,
            String itemName,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal unitPrice,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal qty,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal amount,
            Integer leadTimeDays) {
    }

    public record AwardView(
            String itemCode,
            String supplierCode,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal unitPrice,
            String score,
            String reason,
            String decidedBy,
            LocalDateTime createdAt) {
    }
}
