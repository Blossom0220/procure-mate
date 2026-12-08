package com.procuremate.sourcing.domain;

/** 报价状态常量（与 V1 {@code ck_quote_status} 一致）。 */
public final class QuoteStatus {

    public static final String DRAFT = "DRAFT";
    public static final String SUBMITTED = "SUBMITTED";
    public static final String EXPIRED = "EXPIRED";

    private QuoteStatus() {
    }
}
