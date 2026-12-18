package com.procuremate.ai.api.dto;

import java.time.LocalDate;
import java.util.List;

/**
 * 报价单识别草稿（docs/03 3.6 {@code POST /sourcing/rfqs/{id}/quotes/ocr}）。
 *
 * <p>草稿**不落库**：用户确认后仍走 {@code POST /sourcing/rfqs/{id}/quotes} 的
 * 手工录入接口，保证写入路径只有一条，AI 只负责把纸面搬成结构化草稿。
 *
 * <p>{@code confidence} 与每行 {@code matchConfidence} 是 0–1 的两位小数：
 * 整单为匹配行置信度均值，行级为"物料编码精确命中 = 0.95，名称/规格模糊命中 = 0.75–0.85"。
 * 低于阈值（默认 0.6）的行不进 {@code lines}，而是带着原始文本进 {@code unmatched}，
 * 由用户决定是改编码还是放弃——宁可不认，也不能把猜出来的编码写进比价表。
 *
 * <p>{@code unitPrice}/{@code qty} 保持识别到的原文字符串（不套 4 位金额规范）：
 * 报价单上写 "0.081" 就是 "0.081"，用户核对时要能对上纸面。
 */
public record QuoteDraft(
        String supplierCode,
        double confidence,
        LocalDate validUntil,
        List<Line> lines,
        List<Unmatched> unmatched,
        boolean needConfirm) {

    /** 已对齐到主数据的明细行。 */
    public record Line(
            String itemCode,
            String itemName,
            String unitPrice,
            String qty,
            double matchConfidence) {
    }

    /** 无法对齐到主数据的原始行：保留模型原样描述与原因，便于人工补录。 */
    public record Unmatched(
            String rawText,
            String reason) {
    }
}
