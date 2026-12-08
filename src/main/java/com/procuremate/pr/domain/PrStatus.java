package com.procuremate.pr.domain;

/**
 * 需求申请状态与来源常量。
 *
 * <p>用常量而非枚举：数据库存字符串，接口直接透传，枚举会在边界反复转换。
 * 取值与 V1 {@code ck_pr_status} 完全一致，改这里必须同步迁移脚本。
 */
public final class PrStatus {

    /** 草稿：可编辑、可删除明细。 */
    public static final String DRAFT = "DRAFT";
    /** 已提交，等待审批。 */
    public static final String SUBMITTED = "SUBMITTED";
    /** 已批准：可被询价单引用。 */
    public static final String APPROVED = "APPROVED";
    /** 已驳回：终态，只能重新发起新单。 */
    public static final String REJECTED = "REJECTED";
    /** 询价中：由 sourcing 模块在创建询价单时推进。 */
    public static final String SOURCING = "SOURCING";
    /** 已下单：由 po 模块在生成订单时推进。 */
    public static final String ORDERED = "ORDERED";
    /** 已关闭。 */
    public static final String CLOSED = "CLOSED";
    /** 已取消。 */
    public static final String CANCELLED = "CANCELLED";

    /** 审批决策。 */
    public static final String DECISION_APPROVE = "APPROVE";
    public static final String DECISION_REJECT = "REJECT";

    private PrStatus() {
    }
}
