package com.procuremate.inbound.api.dto;

import java.time.LocalDateTime;

/**
 * 收货单列表项（前端配套端点，契约补记于 docs/DECISIONS.md）。
 *
 * <p>有意不含明细：列表页一屏 10 行，逐行拼明细会让查询变成 N+1；只回行数，
 * 要看明细时再走 {@code GET /inbound/receipts/{id}}。
 */
public record ReceiptListItem(
        Long id,
        String no,
        Long poId,
        String poNo,
        String supplierCode,
        String supplierName,
        String warehouseCode,
        String status,
        LocalDateTime receivedAt,
        String remark,
        long lineCount,
        String createdBy,
        LocalDateTime createdAt) {
}
