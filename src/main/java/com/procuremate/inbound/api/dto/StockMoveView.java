package com.procuremate.inbound.api.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.procuremate.common.api.MoneySerializer;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 库存流水（docs/03 3.8）：{@code qty} 入库为正、出库为负。 */
public record StockMoveView(
        Long id,
        String itemCode,
        String itemName,
        String warehouseCode,
        String bizType,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal qty,
        String refType,
        Long refId,
        LocalDateTime occurredAt,
        String createdBy) {
}
