package com.procuremate.pr.api.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.procuremate.common.api.MoneySerializer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 需求申请详情视图。字段名与 docs/03 3.5 的响应示例逐一对齐。
 *
 * <p>{@code requesterName} 是 join {@code mdm_user} 得来的冗余展示字段，
 * 单据本身只存 {@code requester_id}。
 */
public record PrView(
        Long id,
        String no,
        String deptCode,
        Long requesterId,
        String requesterName,
        String status,
        LocalDate expectDate,
        @JsonSerialize(using = MoneySerializer.class) BigDecimal totalAmount,
        String source,
        String remark,
        LocalDateTime createdAt,
        Integer version,
        List<PrLineView> lines) {

    /** 明细行；{@code amount = qty × estPrice}，由服务端计算后下发。 */
    public record PrLineView(
            Integer lineNo,
            Long itemId,
            String itemCode,
            String itemName,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal qty,
            String unit,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal estPrice,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal amount,
            String remark) {
    }
}
