package com.procuremate.common.api;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 金额序列化：{@link BigDecimal} 一律输出为 4 位小数**字符串**。
 *
 * <p>依据 docs/03 第 3.1 节"金额字符串化"：JSON 数字在 JS 侧只有 53 位精度，
 * 采购单价常见 4 位小数（0.0810），用 double 会丢精度。
 *
 * <p>使用方式：字段或 DTO 上标 {@code @JsonSerialize(using = MoneySerializer.class)}。
 * 反序列化不需要特殊处理（Jackson 可直接把字符串读成 BigDecimal）。
 */
public class MoneySerializer extends JsonSerializer<BigDecimal> {

    public static final int SCALE = 4;

    public static String format(BigDecimal value) {
        return value == null ? null : value.setScale(SCALE, RoundingMode.HALF_UP).toPlainString();
    }

    @Override
    public void serialize(BigDecimal value, JsonGenerator gen, SerializerProvider serializers)
            throws IOException {
        if (value == null) {
            gen.writeNull();
            return;
        }
        gen.writeString(format(value));
    }
}
