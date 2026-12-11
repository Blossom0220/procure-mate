package com.procuremate.ai.structured;

import java.util.List;

/**
 * 模型的结构化输出契约（docs/04 4.7）。
 *
 * <p>两个与文档示例不同、但必须这么写的地方：
 * <ul>
 *   <li>{@code expectDate} 用 {@code String} 而不是 {@code LocalDate}：模型在"信息不足"
 *       时会输出空串 {@code ""}，Jackson 反序列化到 {@code LocalDate} 会直接抛异常，
 *       一次可降级的字段缺失就变成了 {@code 90003}。这里先接住、再由 Service 宽松解析，
 *       解析不出来就当"没识别到日期"。</li>
 *   <li>字段只有一层嵌套（{@code lines[]}），docs/04 4.7 明确禁止超过三层的结构——
 *       层数越多模型越容易漏字段。</li>
 * </ul>
 *
 * <p>本类只用于 {@code .entity(PrDraftModel.class)}，不参与对外响应；
 * 对外形状是 {@code PrDraftView}，两者刻意分开：模型契约会随提示词调整，
 * 对外契约要稳定。
 */
public record PrDraftModel(
        String deptCode,
        String expectDate,
        List<DraftLine> lines,
        List<String> needMoreInfo) {

    public record DraftLine(
            String itemCode,
            String itemName,
            String qty,
            String unit,
            String estPrice,
            Double confidence) {
    }
}
