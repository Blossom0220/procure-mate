package com.procuremate.sourcing.api.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 询价单列表行（{@code GET /sourcing/rfqs}）。
 *
 * <p>{@code docs/03} 3.6 原先只给了单号详情端点；前端需要按状态/关键字翻页浏览询价单，
 * 这里补一个只带汇总字段的轻量列表视图，避免列表页对每一行都拉一次完整详情。
 * 详情仍以 {@link RfqView} 为准。
 */
public record RfqListItem(
        Long id,
        String no,
        Long prId,
        String prNo,
        String status,
        LocalDateTime deadline,
        String createdBy,
        LocalDateTime createdAt,
        Integer version,
        List<String> supplierCodes,
        int lineCount,
        int quoteCount,
        int awardCount) {
}
