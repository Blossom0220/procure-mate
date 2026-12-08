package com.procuremate.po.api.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.procuremate.common.api.MoneySerializer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 采购订单详情（docs/03 3.7）。 */
public record PoView(
        Long id,
        String no,
        String supplierCode,
        String supplierName,
        Long prId,
        String prNo,
        Long rfqId,
        String status,
        LocalDate orderDate,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal totalAmount,
        String currency,
        Integer paymentTerms,
        String source,
        String remark,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal receiveProgress,
        List<PoLineView> lines,
        String createdBy,
        LocalDateTime createdAt,
        Integer version) {

    public record PoLineView(
            Long id,
            Integer lineNo,
            Long itemId,
            String itemCode,
            String itemName,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal qty,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal unitPrice,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal amount,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal receivedQty,
            LocalDate expectDate) {
    }
}
