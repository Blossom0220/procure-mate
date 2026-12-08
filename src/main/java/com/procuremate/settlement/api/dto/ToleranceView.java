package com.procuremate.settlement.api.dto;

import java.math.BigDecimal;

/** 匹配容差回显（docs/03 3.9 的 tolerance），口径来自配置，便于调用方复算。 */
public record ToleranceView(BigDecimal qtyPct, BigDecimal amountPct) {
}
