package com.procuremate.settlement.api.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.procuremate.common.api.MoneySerializer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 发票列表项（前端配套端点，契约补记于 docs/03 3.9 与 docs/DECISIONS.md）。
 *
 * <p>轻量汇总、不带行级差异明细；匹配结果取该发票最近一次 {@code st_match_result}，
 * 未匹配过时为 {@code null}。要看 {@code diffDetail} 走 {@code GET /settlement/invoices/{id}}。
 */
public record InvoiceListItem(
        Long id,
        String no,
        String invoiceNo,
        Long poId,
        String poNo,
        String supplierCode,
        String supplierName,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal amount,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal taxAmount,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal netAmount,
        LocalDate invoiceDate,
        String status,
        String matchResult,
        LocalDateTime matchedAt,
        LocalDateTime createdAt) {
}
