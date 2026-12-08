package com.procuremate.sourcing.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.time.LocalDate;
import java.util.List;

/**
 * 录入报价（docs/03 3.6）。
 *
 * <p>同一供应商重复录入是<b>覆盖语义</b>：明细全量替换（docs/07 边界 14）。
 * {@code validUntil} 为空表示长期有效（边界 11）。
 */
public record QuoteRequest(
        @NotBlank(message = "供应商编码不能为空") String supplierCode,
        LocalDate validUntil,
        Integer leadTimeDays,
        @NotEmpty(message = "报价明细不能为空")
        @Valid List<QuoteLineRequest> lines) {

    public record QuoteLineRequest(
            @NotBlank(message = "物料编码不能为空") String itemCode,
            @NotBlank(message = "单价不能为空") String unitPrice,
            @NotBlank(message = "数量不能为空") String qty) {
    }
}
