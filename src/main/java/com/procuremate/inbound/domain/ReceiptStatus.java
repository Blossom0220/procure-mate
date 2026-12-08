package com.procuremate.inbound.domain;

/**
 * 收货单状态（与 {@code ib_receipt.status} 的 check 约束一致：DRAFT / POSTED / REVERSED）。
 *
 * <p>只有 {@code DRAFT} 可以修改或过账；过账即终态，撤销走 {@code REVERSED}（本期不开放逆操作，
 * 需要冲销时另建红字收货单，见 DECISIONS）。
 */
public final class ReceiptStatus {

    public static final String DRAFT = "DRAFT";
    public static final String POSTED = "POSTED";
    public static final String REVERSED = "REVERSED";

    private ReceiptStatus() {
    }

    public static boolean isDraft(String status) {
        return DRAFT.equals(status);
    }
}
