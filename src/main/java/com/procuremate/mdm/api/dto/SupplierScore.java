package com.procuremate.mdm.api.dto;

import java.math.BigDecimal;

/**
 * 供应商绩效（docs/03 3.4 {@code /mdm/suppliers/{code}/score}）。
 *
 * @param onTimeRate     准时到货率 0–1，4 位小数
 * @param qualityRate    质量合格率 0–1，4 位小数
 * @param orderCount     参与统计的订单数（不含 DRAFT/CANCELLED）
 * @param avgLeadTimeDays 平均交期（天），1 位小数
 */
public record SupplierScore(
        String supplierCode,
        BigDecimal onTimeRate,
        BigDecimal qualityRate,
        long orderCount,
        double avgLeadTimeDays) {
}
