package com.procuremate.mdm.api.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.procuremate.common.api.MoneySerializer;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 物料视图。字段名与 docs/03 3.4 一致（{@code categoryCode}/{@code safetyStock}/{@code enabled}）。
 */
public record ItemView(
        Long id,
        String code,
        String name,
        String spec,
        String categoryCode,
        String unit,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal safetyStock,
        Boolean enabled,
        LocalDateTime updatedAt) {
}
