package com.procuremate.ai.api.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.procuremate.common.api.MoneySerializer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 采购申请草稿（docs/03 3.11 Draft，**未落库**）。
 *
 * <p>几个刻意的形状决定：
 * <ul>
 *   <li>{@code qty} 用 {@code String}：文档示例就是 {@code "200"}，且前端原样回填到
 *       新建页的输入框，转成数字再回来会引出 {@code 200} 与 {@code 200.0000} 的展示差异；</li>
 *   <li>{@code estPrice} 用 {@code BigDecimal} + {@link MoneySerializer}：这是要参与
 *       金额计算的字段，四位小数是硬口径；</li>
 *   <li>{@code itemCode} 可以为 {@code null}：多候选时不猜，改在 {@code needMoreInfo} 里请人挑。</li>
 * </ul>
 */
public record PrDraftView(
        String deptCode,
        LocalDate expectDate,
        List<DraftLine> lines,
        List<String> needMoreInfo,
        String rawText,
        ModelTrace modelTrace) {

    /** 一行草稿。{@code confidence} 只在模型给出时有值，规则兜底给命中比例。 */
    public record DraftLine(
            String itemCode,
            String itemName,
            String qty,
            String unit,
            @JsonSerialize(using = MoneySerializer.class) BigDecimal estPrice,
            Double confidence) {
    }

    /**
     * 调用轨迹。
     *
     * <p>{@code fallback=true} 表示这次没有走模型（没配 Key 或模型调用失败后降级到规则），
     * 运维看这一个字段就知道"答案是谁给的"，不必翻日志。
     */
    public record ModelTrace(int toolCalls, long latencyMs, boolean fallback) {
    }
}
