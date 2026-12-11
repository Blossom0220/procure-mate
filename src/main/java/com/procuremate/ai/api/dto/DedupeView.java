package com.procuremate.ai.api.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 物料语义去重结果（docs/03 3.11）。
 *
 * <p>{@code candidates} 只含"字面已经很像"的 Top5，{@code verdict} 是模型对每一对的
 * 语义判定；模型不可用时 {@code verdict/reason} 为 null、{@code degraded=true}，
 * 前端据此提示"请人工确认"，而不是把 null 当成 DIFFERENT——那会让人以为已经判过。
 *
 * @param name       输入名称（回显，便于前端区分并发请求）
 * @param spec       输入规格
 * @param candidates 候选物料，按相似度降序
 * @param degraded   true 表示只做了字面相似度，没有模型判定
 */
public record DedupeView(String name, String spec, List<Candidate> candidates, boolean degraded) {

    /**
     * 单个候选。
     *
     * @param itemCode   主数据里的物料编码（唯一可信字段）
     * @param itemName   物料名称
     * @param spec       规格
     * @param unit       单位
     * @param similarity 向量余弦相似度，保留 4 位
     * @param verdict    SAME / SUBSTITUTE / DIFFERENT；模型不可用时为 null
     * @param reason     一句话判定依据；模型不可用时为 null
     */
    public record Candidate(String itemCode, String itemName, String spec, String unit,
                            BigDecimal similarity, String verdict, String reason) {
    }
}
