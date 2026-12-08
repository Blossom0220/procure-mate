package com.procuremate.inbound.api.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.procuremate.common.api.MoneySerializer;

import java.math.BigDecimal;

/**
 * 库存余额（docs/03 3.8）。
 *
 * <p>{@code available = on_hand - allocated}，{@code belowSafety = on_hand < safety_stock}：
 * 低于安全库存只看实际在库，不看在途占用。
 */
public record StockView(
        String itemCode,
        String itemName,
        String warehouseCode,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal onHand,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal allocated,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal available,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal safetyStock,
        boolean belowSafety) {
}
