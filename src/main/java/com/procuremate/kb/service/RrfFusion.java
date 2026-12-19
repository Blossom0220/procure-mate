package com.procuremate.kb.service;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 倒数排名融合（Reciprocal Rank Fusion，docs/04 4.6 在线检索步骤 ④、docs/06 6.4）。
 *
 * <p>纯函数：只依赖各路命中的顺序与权重，不关心正文、向量或数据库，便于单测把
 * "融合规则"固定下来（不随 local-hash / 真实 embedding 的分数分布漂移）。
 *
 * <p>公式：{@code score(id) = Σ weight(source) / (k + rank(source, id))}，其中
 * {@code rank} 从 1 开始。同一路里重复出现的 chunkId 只按第一次（最靠前）的排名
 * 计一次，但重复项仍占据列表位置（不会让后面的命中名次提前）。
 *
 * <p>排序：score 降序；同分按 chunkId 升序，保证结果完全可复现——本地哈希向量下
 * 同分并不罕见，依赖 {@code HashMap} 迭代顺序会让单测与端到端偶发不一致。
 */
public final class RrfFusion {

    private RrfFusion() {
    }

    /**
     * 单条融合结果。
     *
     * @param chunkId 命中切片的 id
     * @param score   融合分（各路 {@code weight / (k + rank)} 累加）
     * @param ranks   各路名次（1 起），路名与输入 {@code rankedLists} 的 key 一致
     */
    public record Fused(long chunkId, double score, Map<String, Integer> ranks) {
    }

    /**
     * 融合多路有序命中。
     *
     * @param rankedLists 路名 → 按相关度降序排列的 chunkId 列表
     * @param weights     路名 → 权重；未配置的路默认 1.0
     * @param k           RRF 常数，必须大于 0（docs/06 默认 60）
     */
    public static List<Fused> fuse(Map<String, List<Long>> rankedLists,
                                   Map<String, Double> weights, int k) {
        if (k <= 0) {
            throw new IllegalArgumentException("RRF 常数 k 必须大于 0");
        }
        if (rankedLists == null || rankedLists.isEmpty()) {
            return List.of();
        }
        Map<String, Double> effectiveWeights = weights == null ? Map.of() : weights;
        Map<Long, Double> scores = new HashMap<>();
        Map<Long, Map<String, Integer>> ranks = new HashMap<>();
        for (Map.Entry<String, List<Long>> entry : rankedLists.entrySet()) {
            String source = entry.getKey();
            List<Long> ids = entry.getValue();
            if (ids == null || ids.isEmpty()) {
                continue;
            }
            double weight = effectiveWeights.getOrDefault(source, 1.0);
            Set<Long> seen = new HashSet<>();
            for (int i = 0; i < ids.size(); i++) {
                Long chunkId = ids.get(i);
                if (chunkId == null || !seen.add(chunkId)) {
                    continue;
                }
                int rank = i + 1;
                scores.merge(chunkId, weight / (k + rank), Double::sum);
                ranks.computeIfAbsent(chunkId, ignored -> new LinkedHashMap<>()).put(source, rank);
            }
        }
        return scores.entrySet().stream()
                .map(e -> new Fused(e.getKey(), e.getValue(), ranks.get(e.getKey())))
                .sorted(Comparator.comparingDouble(Fused::score).reversed()
                        .thenComparingLong(Fused::chunkId))
                .toList();
    }
}
