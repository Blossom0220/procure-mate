package com.procuremate.common.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.procuremate.common.error.ErrorCode;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B1 金额与错误码契约：金额必须输出为 4 位小数字符串，不得被序列化成 JSON 数字。
 */
@Tag("unit")
class MoneyContractTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void moneyIsSerializedAsStringWithFourScale() throws Exception {
        String json = mapper.writeValueAsString(new Holder(new BigDecimal("0.0810")));
        assertThat(json).isEqualTo("{\"amount\":\"0.0810\"}");
    }

    @Test
    void moneyNormalizesScaleAndRounding() throws Exception {
        String json = mapper.writeValueAsString(new Holder(new BigDecimal("16.2")));
        assertThat(json).isEqualTo("{\"amount\":\"16.2000\"}");

        String rounded = mapper.writeValueAsString(new Holder(new BigDecimal("0.08105")));
        assertThat(rounded).isEqualTo("{\"amount\":\"0.0811\"}");
    }

    @Test
    void nullMoneyStaysNull() throws Exception {
        assertThat(mapper.writeValueAsString(new Holder(null))).isEqualTo("{\"amount\":null}");
    }

    @Test
    void moneyMultiplyKeepsScale() {
        assertThat(Money.multiply(new BigDecimal("0.0810"), new BigDecimal("200")).toPlainString())
                .isEqualTo("16.2000");
        assertThat(Money.sum(new BigDecimal("16.2"), new BigDecimal("0.0001")).toPlainString())
                .isEqualTo("16.2001");
    }

    @Test
    void errorCodesCoverS1Needs() {
        assertThat(ErrorCode.PARAM_INVALID.code()).isEqualTo("10001");
        assertThat(ErrorCode.NOT_FOUND.code()).isEqualTo("10004");
        assertThat(ErrorCode.OPTIMISTIC_LOCK.code()).isEqualTo("10006");
        // 8 个 S1 业务错误码必须存在，且前置校验失败不能是 5xx
        assertThat(ErrorCode.ITEM_CODE_EXISTS.httpStatus().value()).isEqualTo(409);
        assertThat(ErrorCode.PR_STATUS_INVALID.code()).isEqualTo("30001");
        assertThat(ErrorCode.RECEIPT_QTY_EXCEED.code()).isEqualTo("60001");
        // 70001 按 docs/07 约定返回 HTTP 200
        assertThat(ErrorCode.MATCH_HAS_DIFF.httpStatus().value()).isEqualTo(200);
        // S1 不做 OCR，入口需要 80005
        assertThat(ErrorCode.QUOTE_OCR_FAILED.httpStatus().value()).isEqualTo(422);
    }

    record Holder(@com.fasterxml.jackson.databind.annotation.JsonSerialize(
            using = MoneySerializer.class) BigDecimal amount) {
    }
}
