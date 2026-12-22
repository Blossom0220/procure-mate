package com.procuremate.kb.api.dto;

import java.util.List;

/**
 * 检索响应（docs/03 3.10）。
 *
 * <p>{@code took} 是毫秒整数，用于观察"召回慢"是 PG 还是回填 MySQL 造成的。
 * {@code hits[].title} 来自 MySQL 回填——PG 里没有标题（跨库 JOIN 不存在）。
 */
public record KbSearchResponse(List<Hit> hits, int took) {

    /**
     * 单条命中。
     *
     * @param score RRF 融合分（B16b 起），保留 4 位；不是余弦相似度
     */
    public record Hit(
            Long chunkId,
            Long documentId,
            String title,
            Integer pageNo,
            Double score,
            String content,
            String docType,
            String supplierCode) {
    }
}
