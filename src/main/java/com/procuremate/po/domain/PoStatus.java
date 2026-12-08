package com.procuremate.po.domain;

/**
 * 采购订单状态（与 {@code po_order.status} 的 check 约束一一对应）。
 *
 * <p>流转主线：{@code DRAFT → PENDING_APPROVAL → APPROVED → PARTIAL_RECEIVED → RECEIVED}，
 * 未收货前任意态可 {@code CANCELLED}。收货相关两个状态由 inbound 模块在过账事务里回写。
 */
public final class PoStatus {

    public static final String DRAFT = "DRAFT";
    public static final String PENDING_APPROVAL = "PENDING_APPROVAL";
    public static final String APPROVED = "APPROVED";
    public static final String PARTIAL_RECEIVED = "PARTIAL_RECEIVED";
    public static final String RECEIVED = "RECEIVED";
    public static final String CLOSED = "CLOSED";
    public static final String CANCELLED = "CANCELLED";

    private PoStatus() {
    }

    /** 未进入收货环节的状态，取消只允许在这几个状态上发生。 */
    public static boolean cancellable(String status) {
        return DRAFT.equals(status) || PENDING_APPROVAL.equals(status) || APPROVED.equals(status);
    }
}
