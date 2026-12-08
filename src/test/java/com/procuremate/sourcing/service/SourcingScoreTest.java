package com.procuremate.sourcing.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 比价评分单测（docs/05 5.2）：覆盖满分、惩罚、封顶、缺绩效数据四类边界。
 *
 * <p>这些用例就是加权分公式的可执行规格——改公式必须先改这里。
 */
@Tag("unit")
class SourcingScoreTest {

    @Test
    @DisplayName("最低价得 100 分，价高按比例折算")
    void priceScoreIsRelativeToBest() {
        SourcingScore.Detail cheapest = SourcingScore.score(
                new SourcingScore.QuoteInput(new BigDecimal("1.0000"), 10, null, null),
                new BigDecimal("1.0000"), 10);
        assertThat(cheapest.price()).isEqualByComparingTo("100.00");

        SourcingScore.Detail pricier = SourcingScore.score(
                new SourcingScore.QuoteInput(new BigDecimal("2.0000"), 10, null, null),
                new BigDecimal("1.0000"), 10);
        assertThat(pricier.price()).isEqualByComparingTo("50.00");
    }

    @Test
    @DisplayName("交期最短得 100 分，每多 10 天扣三分之一，超过 30 天归零")
    void deliveryScoreDecaysWithLeadTime() {
        SourcingScore.Detail same = SourcingScore.score(
                new SourcingScore.QuoteInput(BigDecimal.ONE, 10, null, null), BigDecimal.ONE, 10);
        assertThat(same.delivery()).isEqualByComparingTo("100.00");

        SourcingScore.Detail slower = SourcingScore.score(
                new SourcingScore.QuoteInput(BigDecimal.ONE, 20, null, null), BigDecimal.ONE, 10);
        assertThat(slower.delivery()).isEqualByComparingTo("66.67");

        SourcingScore.Detail tooSlow = SourcingScore.score(
                new SourcingScore.QuoteInput(BigDecimal.ONE, 40, null, null), BigDecimal.ONE, 10);
        assertThat(tooSlow.delivery()).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("取不到准时率与合格率时按 0 分，不按中性分")
    void missingPerformanceCountsAsZero() {
        SourcingScore.Detail detail = SourcingScore.score(
                new SourcingScore.QuoteInput(BigDecimal.ONE, 10, null, null), BigDecimal.ONE, 10);
        assertThat(detail.onTime()).isEqualByComparingTo("0.00");
        assertThat(detail.quality()).isEqualByComparingTo("0.00");
        assertThat(detail.weighted()).isEqualByComparingTo("75.00");
    }

    @Test
    @DisplayName("加权总分严格按 0.5/0.25/0.15/0.10 计算")
    void weightedFormula() {
        SourcingScore.Detail detail = SourcingScore.score(
                new SourcingScore.QuoteInput(new BigDecimal("10.0000"), 10,
                        new BigDecimal("0.9600"), new BigDecimal("0.9800")),
                new BigDecimal("10.0000"), 10);
        // 0.5×100 + 0.25×100 + 0.15×96 + 0.10×98 = 50 + 25 + 14.4 + 9.8
        assertThat(detail.weighted()).isEqualByComparingTo("99.20");
    }

    @Test
    @DisplayName("0 元样品价按满分处理，不除零")
    void zeroPriceIsNotFatal() {
        SourcingScore.Detail detail = SourcingScore.score(
                new SourcingScore.QuoteInput(BigDecimal.ZERO, 10, null, null), BigDecimal.ZERO, 10);
        assertThat(detail.price()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("费率超过 1 或为负时封顶 0–100")
    void ratesAreClamped() {
        SourcingScore.Detail high = SourcingScore.score(
                new SourcingScore.QuoteInput(BigDecimal.ONE, 10, new BigDecimal("1.5000"), new BigDecimal("2.0000")),
                BigDecimal.ONE, 10);
        assertThat(high.onTime()).isEqualByComparingTo("100.00");
        assertThat(high.quality()).isEqualByComparingTo("100.00");

        SourcingScore.Detail negative = SourcingScore.score(
                new SourcingScore.QuoteInput(BigDecimal.ONE, 10, new BigDecimal("-0.5000"), null),
                BigDecimal.ONE, 10);
        assertThat(negative.onTime()).isEqualByComparingTo("0.00");
    }
}
