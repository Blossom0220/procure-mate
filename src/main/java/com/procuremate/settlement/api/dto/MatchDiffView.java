package com.procuremate.settlement.api.dto;

import java.math.BigDecimal;

/**
 * 行级差异明细（docs/03 3.9 的 diffDetail 元素）。
 *
 * <p>{@code invoicedQty} 是由发票金额反推的累计开票数量：发票没有物料明细行，
 * 只能按该行金额占订单金额的比例分摊，再除以行单价。
 */
public record MatchDiffView(
        String itemCode,
        String itemName,
        BigDecimal poQty,
        BigDecimal grQty,
        BigDecimal invoicedQty,
        BigDecimal diffQty,
        BigDecimal unitPrice) {
}
