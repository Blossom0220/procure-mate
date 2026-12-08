package com.procuremate.mdm.api.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.procuremate.common.api.MoneySerializer;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 物料新建/更新请求。
 *
 * <p>更新时 {@code code} 被忽略（路径参数为准，docs/03 3.4"全量更新不含 code"）；
 * 因此这里不加 {@code @NotBlank} 由 Service 在新建时校验。
 */
public record ItemRequest(
        @Size(max = 64) String code,
        @NotBlank @Size(max = 200) String name,
        @Size(max = 500) String spec,
        @NotBlank @Size(max = 32) String categoryCode,
        @NotBlank @Size(max = 16) String unit,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal safetyStock,
        Boolean enabled) {
}
