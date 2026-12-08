package com.procuremate.inbound.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * 创建收货草稿（docs/03 3.8）。
 *
 * <p>数量用字符串接收：{@code decimal(18,4)} 经 double 中转会丢精度，{@code Money.of(String)} 直接转 BigDecimal。
 */
public record ReceiptCreateRequest(
        @NotNull(message = "poId 不能为空") Long poId,
        String warehouseCode,
        String remark,
        @NotEmpty(message = "收货单明细不能为空") @Valid List<ReceiptLineRequest> lines) {

    public record ReceiptLineRequest(
            @NotNull(message = "poLineId 不能为空") Long poLineId,
            @NotBlank(message = "收货数量不能为空") String qty,
            @NotBlank(message = "合格数量不能为空") String qualifiedQty,
            @NotBlank(message = "不合格数量不能为空") String rejectQty) {
    }
}
