package com.procuremate.mdm.api.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.procuremate.common.api.MoneySerializer;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 近 N 月成交价格统计（docs/03 3.4 价格统计响应）。
 *
 * <p>{@code lastPrice}/{@code lastOrderDate} 在无历史成交时为 {@code 0.0000}/{@code null}。
 */
public record PriceStats(
        String itemCode,
        int months,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal avgPrice,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal minPrice,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal maxPrice,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal lastPrice,
        LocalDate lastOrderDate,
        long sampleCount) {
}
