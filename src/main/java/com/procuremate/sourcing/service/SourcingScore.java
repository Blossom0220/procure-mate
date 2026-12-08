package com.procuremate.sourcing.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 询价比价评分（docs/05 5.2），**纯函数**，不依赖数据库和 Spring，便于单测覆盖边界。
 *
 * <pre>
 *   priceScore    = 100 × (bestPrice / price)          // 最低价得满分
 *   deliveryScore = 100 × max(0, 1 - (lead − minLead) / 30)
 *   onTimeScore   = onTimeRate  × 100
 *   qualityScore  = qualityRate × 100
 *   weighted      = 0.5×price + 0.25×delivery + 0.15×onTime + 0.10×quality
 * </pre>
 *
 * <p>几个刻意的取舍：
 * <ul>
 *   <li>单价 ≤ 0（0 元样品）按满分算，否则会除零；</li>
 *   <li>交期差超过 30 天记 0 分，不再往负数走；</li>
 *   <li>准时率/合格率取不到（新供应商、库里还没收货单）记 0 分，与
 *       {@code MdmService.supplierScore} 的口径一致 —— 惩罚新供应商是业务选择，
 *       想改成中性分只需改这一个方法。</li>
 * </ul>
 */
public final class SourcingScore {

    /** 交期惩罚的时间尺度：晚 30 天得 0 分。 */
    public static final int DELIVERY_WINDOW_DAYS = 30;

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal W_PRICE = new BigDecimal("0.5");
    private static final BigDecimal W_DELIVERY = new BigDecimal("0.25");
    private static final BigDecimal W_ON_TIME = new BigDecimal("0.15");
    private static final BigDecimal W_QUALITY = new BigDecimal("0.10");

    private static final int SCALE = 2;

    private SourcingScore() {
    }

    /**
     * 一条报价的输入。
     *
     * @param unitPrice   单价（必填，≥0）
     * @param leadTimeDays 交期天数（报价单未填时由调用方回退到供应商主数据）
     * @param onTimeRate  准时率 0–1，取不到传 {@code null}
     * @param qualityRate 合格率 0–1，取不到传 {@code null}
     */
    public record QuoteInput(BigDecimal unitPrice, int leadTimeDays,
                             BigDecimal onTimeRate, BigDecimal qualityRate) {
    }

    /** 分项得分与加权总分，全部保留 2 位小数。 */
    public record Detail(BigDecimal price, BigDecimal delivery, BigDecimal onTime,
                         BigDecimal quality, BigDecimal weighted) {
    }

    /**
     * @param quote           被评分报价
     * @param bestPrice       同一物料行的最低单价
     * @param minLeadTimeDays 同一物料行的最短交期
     */
    public static Detail score(QuoteInput quote, BigDecimal bestPrice, int minLeadTimeDays) {
        BigDecimal price = priceScore(quote.unitPrice(), bestPrice);
        BigDecimal delivery = deliveryScore(quote.leadTimeDays(), minLeadTimeDays);
        BigDecimal onTime = rateScore(quote.onTimeRate());
        BigDecimal quality = rateScore(quote.qualityRate());
        BigDecimal weighted = price.multiply(W_PRICE)
                .add(delivery.multiply(W_DELIVERY))
                .add(onTime.multiply(W_ON_TIME))
                .add(quality.multiply(W_QUALITY))
                .setScale(SCALE, RoundingMode.HALF_UP);
        return new Detail(price, delivery, onTime, quality, weighted);
    }

    static BigDecimal priceScore(BigDecimal unitPrice, BigDecimal bestPrice) {
        if (bestPrice == null || bestPrice.signum() <= 0) {
            return HUNDRED.setScale(SCALE);
        }
        if (unitPrice == null || unitPrice.signum() <= 0) {
            return HUNDRED.setScale(SCALE);
        }
        BigDecimal ratio = bestPrice.divide(unitPrice, 6, RoundingMode.HALF_UP);
        return clamp(HUNDRED.multiply(ratio));
    }

    static BigDecimal deliveryScore(int leadTimeDays, int minLeadTimeDays) {
        int extra = Math.max(0, leadTimeDays - minLeadTimeDays);
        BigDecimal penalty = BigDecimal.valueOf(extra)
                .divide(BigDecimal.valueOf(DELIVERY_WINDOW_DAYS), 6, RoundingMode.HALF_UP);
        return clamp(HUNDRED.multiply(BigDecimal.ONE.subtract(penalty)));
    }

    static BigDecimal rateScore(BigDecimal rate) {
        if (rate == null) {
            return BigDecimal.ZERO.setScale(SCALE);
        }
        return clamp(HUNDRED.multiply(rate));
    }

    private static BigDecimal clamp(BigDecimal value) {
        BigDecimal bounded = value.max(BigDecimal.ZERO).min(HUNDRED);
        return bounded.setScale(SCALE, RoundingMode.HALF_UP);
    }
}
