package com.procuremate.inbound.api.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.procuremate.common.api.MoneySerializer;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 收货单详情（docs/03 3.8）。 */
public record ReceiptView(
        Long id,
        String no,
        Long poId,
        String poNo,
        String supplierCode,
        String supplierName,
        String warehouseCode,
        String status,
        LocalDateTime receivedAt,
        String remark,
        List<ReceiptLineView> lines,
        String createdBy,
        LocalDateTime createdAt,
        Integer version) {

    public record ReceiptLineView(
            Long id,
            Integer lineNo,
            Long poLineId,
            Integer poLineNo,
            Long itemId,
            String itemCode,
            String itemName,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal qty,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal qualifiedQty,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal rejectQty) {
    }
}
