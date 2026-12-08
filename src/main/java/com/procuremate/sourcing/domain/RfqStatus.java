package com.procuremate.sourcing.domain;

/**
 * 询价单状态常量（与 V1 {@code ck_rfq_status} 一致）。
 *
 * <pre>
 *   DRAFT ──首条报价──▶ SENT ──再收报价──▶ QUOTING ──全部行定标/手工关闭──▶ CLOSED
 * </pre>
 * 状态只由服务层推进，接口不接受客户端传状态。
 */
public final class RfqStatus {

    public static final String DRAFT = "DRAFT";
    public static final String SENT = "SENT";
    public static final String QUOTING = "QUOTING";
    public static final String CLOSED = "CLOSED";

    private RfqStatus() {
    }
}
