package com.procuremate.settlement.api.dto;

import com.procuremate.settlement.domain.MatchResult;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 匹配响应（docs/03 3.9）。
 *
 * <p>三个汇总口径固定下来，避免调用方自己算：{@code receivedAmount} 为按已收数量计的应付金额，
 * {@code invoicedAmount} 为该 PO 累计开票净额（含本张），{@code expectedAmount} 与前者同义、
 * 单列是为了让 90010 之类的口径告警能直接对比。
 */
public record MatchView(
        Long invoiceId,
        String invoiceNo,
        String status,
        Long poId,
        String poNo,
        MatchResult result,
        BigDecimal receivedAmount,
        BigDecimal expectedAmount,
        BigDecimal invoicedAmount,
        List<MatchDiffView> diffDetail,
        ToleranceView tolerance,
        LocalDateTime createdAt) {
}
