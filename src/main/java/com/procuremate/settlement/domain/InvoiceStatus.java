package com.procuremate.settlement.domain;

/**
 * 发票状态机（docs/02「Invoice：REGISTERED ─▶ MATCHED / MISMATCH ─▶ PAID」）。
 */
public enum InvoiceStatus {
    REGISTERED,
    MATCHED,
    MISMATCH,
    PAID
}
