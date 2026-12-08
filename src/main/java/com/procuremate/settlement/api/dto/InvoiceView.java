package com.procuremate.settlement.api.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 发票详情（docs/03 3.9 的 {@code GET /settlement/invoices/{id}}）。
 *
 * <p>{@code warning} 只承载"不阻断"的业务提醒：docs/07 边界 25 要求累计开票超订单金额 110% 时告警。
 */
public record InvoiceView(
        Long id,
        String no,
        String invoiceNo,
        Long poId,
        String poNo,
        String supplierCode,
        String supplierName,
        BigDecimal amount,
        BigDecimal taxAmount,
        BigDecimal netAmount,
        LocalDate invoiceDate,
        String status,
        String warning,
        MatchView match,
        String createdBy,
        LocalDateTime createdAt,
        Integer version) {
}
