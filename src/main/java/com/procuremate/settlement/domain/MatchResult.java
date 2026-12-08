package com.procuremate.settlement.domain;

/**
 * 三单匹配结论（docs/05 5.4、docs/02 {@code ck_match_result}）。
 *
 * <p>{@link #MISMATCH} 不是这里的取值：发票状态用 {@link InvoiceStatus#MISMATCH}，
 * 匹配结果必须落到具体差异类型上，前端据此渲染提示。
 */
public enum MatchResult {
    MATCHED,
    QTY_DIFF,
    PRICE_DIFF,
    AMOUNT_DIFF
}
