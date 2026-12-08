package com.procuremate.common.api;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 金额计算工具：统一 4 位小数、HALF_UP 舍入，避免各处 {@code setScale} 写法不一致。
 *
 * <p>金额一律用 {@link BigDecimal}，禁止 {@code double}/{@code float}。
 */
public final class Money {

    public static final int SCALE = 4;

    private Money() {
    }

    public static BigDecimal of(BigDecimal value) {
        return value == null ? BigDecimal.ZERO.setScale(SCALE) : value.setScale(SCALE, RoundingMode.HALF_UP);
    }

    public static BigDecimal of(String value) {
        return value == null || value.isBlank() ? of((BigDecimal) null) : of(new BigDecimal(value.trim()));
    }

    /** 行金额 = 单价 × 数量。 */
    public static BigDecimal multiply(BigDecimal price, BigDecimal qty) {
        return of(of(price).multiply(of(qty)));
    }

    public static BigDecimal sum(BigDecimal a, BigDecimal b) {
        return of(of(a).add(of(b)));
    }

    public static boolean isPositive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    public static boolean isNonNegative(BigDecimal value) {
        return value != null && value.signum() >= 0;
    }
}
