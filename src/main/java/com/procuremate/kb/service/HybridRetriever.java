package com.procuremate.kb.service;

import com.procuremate.kb.config.KbProperties;
import com.procuremate.kb.infra.ChunkStore;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 混合检索核心（docs/08 T4.3、docs/04 4.6「检索（在线）」）。
 *
 * <p>三路召回：
 * <ol>
 *   <li><b>向量</b>：{@code vec_chunk.embedding} 余弦相似度 topK；</li>
 *   <li><b>全文</b>：{@code vec_chunk.tsv} + {@code plainto_tsquery('simple', query)} topK；</li>
 *   <li><b>编号精确</b>：查询里抽出编号类 token 后用 {@code ILIKE} 召回（合同号、
 *       供应商编码、物料编码等）——{@code 'simple'} 分词对连续中文与带连字符编号
 *       都不可靠，这一路是"编号类查询能召回"的保底。</li>
 * </ol>
 *
 * <p>三路结果交给 {@link RrfFusion} 融合，{@code k} 取 {@code ai.rag.rrf-k}
 * （默认 60）。编号路权重 {@link #IDENTIFIER_WEIGHT} = 2.0：编号精确命中通常唯一，
 * 而向量路在 local-hash 或长查询下会带回大量噪声，等权融合无法让精确命中进前列。
 *
 * <p>本类只负责"召回 + 融合"，不做 MySQL 回填、可见性过滤与 finalTopN 截断——
 * 那些仍归 {@link KbService}（跨库、需要文档标题与状态）。因此这里返回的列表长度
 * 可大于 {@code finalTopN}，由调用方过滤不可见文档后再截断。
 */
@Component
public class HybridRetriever {

    public static final String SOURCE_VECTOR = "vector";
    public static final String SOURCE_FULLTEXT = "fulltext";
    public static final String SOURCE_IDENTIFIER = "identifier";

    /** 编号精确召回的 RRF 权重（向量/全文均为 1.0）。 */
    static final double IDENTIFIER_WEIGHT = 2.0;

    /** 编号 token：ASCII 字母数字起头，中间允许 {@code . _ / -}。 */
    private static final Pattern IDENTIFIER_TOKEN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/-]*");

    /** 太短的 token（如 M10 的 3 位）不算编号：误触发 ILIKE 会把常见词当编号扫全表。 */
    private static final int MIN_IDENTIFIER_LENGTH = 4;

    private final ChunkStore chunkStore;
    private final KbProperties properties;

    public HybridRetriever(ChunkStore chunkStore, KbProperties properties) {
        this.chunkStore = chunkStore;
        this.properties = properties;
    }

    /**
     * 混合命中。
     *
     * @param chunk             原始命中（元数据用于后续回填与组响应）
     * @param vectorRank        向量路名次（1 起；未命中为 null）
     * @param fulltextRank      全文路名次（未命中为 null）
     * @param identifierRank    编号路名次（未命中为 null）
     * @param score             RRF 融合分
     */
    public record HybridHit(ChunkStore.Hit chunk, Integer vectorRank, Integer fulltextRank,
                            Integer identifierRank, double score) {
    }

    /**
     * 执行三路召回并做 RRF 融合，返回最多 {@code topK} 条（按融合分降序）。
     *
     * @param query        原始查询，内部 strip；可包含编号 token
     * @param queryVector  已向量化的查询；null 表示不走向量路（测试/降级用）
     * @param docTypes     已规范化的类型过滤，空表示不限
     * @param topK         单路召回上限，至少 1
     */
    public List<HybridHit> retrieve(String query, float[] queryVector, List<String> docTypes,
                                    String supplierCode, String categoryCode, int topK) {
        String normalized = query == null ? "" : query.strip();
        int limit = Math.max(1, topK);

        List<ChunkStore.Hit> vectorHits = queryVector == null
                ? List.of()
                : chunkStore.search(queryVector, docTypes, supplierCode, categoryCode, limit,
                        properties.getSimilarityThreshold());
        List<ChunkStore.Hit> fulltextHits = normalized.isEmpty()
                ? List.of()
                : chunkStore.searchFullText(normalized, docTypes, supplierCode, categoryCode, limit);
        List<String> identifiers = extractIdentifiers(normalized);
        List<ChunkStore.Hit> identifierHits = identifiers.isEmpty()
                ? List.of()
                : chunkStore.searchIdentifiers(identifiers, docTypes, supplierCode, categoryCode, limit);

        Map<Long, ChunkStore.Hit> byId = new LinkedHashMap<>();
        Map<String, List<Long>> lists = new LinkedHashMap<>();
        addList(byId, lists, SOURCE_VECTOR, vectorHits);
        addList(byId, lists, SOURCE_FULLTEXT, fulltextHits);
        addList(byId, lists, SOURCE_IDENTIFIER, identifierHits);
        if (lists.isEmpty()) {
            return List.of();
        }

        Map<String, Double> weights = new LinkedHashMap<>();
        weights.put(SOURCE_VECTOR, 1.0);
        weights.put(SOURCE_FULLTEXT, 1.0);
        weights.put(SOURCE_IDENTIFIER, IDENTIFIER_WEIGHT);
        int rrfK = properties.getRrfK() > 0 ? properties.getRrfK() : 60;
        List<RrfFusion.Fused> fused = RrfFusion.fuse(lists, weights, rrfK);

        List<HybridHit> result = new ArrayList<>(Math.min(limit, fused.size()));
        for (RrfFusion.Fused item : fused) {
            if (result.size() >= limit) {
                break;
            }
            ChunkStore.Hit chunk = byId.get(item.chunkId());
            if (chunk == null) {
                continue;
            }
            Map<String, Integer> ranks = item.ranks();
            result.add(new HybridHit(chunk,
                    ranks.get(SOURCE_VECTOR),
                    ranks.get(SOURCE_FULLTEXT),
                    ranks.get(SOURCE_IDENTIFIER),
                    item.score()));
        }
        return result;
    }

    /**
     * 抽取查询里的编号类 token。
     *
     * <p>规则：ASCII 字母数字混合、去尾后长度 ≥4、可含 {@code . _ / -} 分隔符；
     * 纯数字（日期、年份）与纯中文不算编号。例如：
     * <ul>
     *   <li>{@code "HT-2025-001"} → {@code ["HT-2025-001"]}</li>
     *   <li>{@code "ISO14001 环境管理体系"} → {@code ["ISO14001"]}</li>
     *   <li>{@code "质量异议期是多久"} → 空</li>
     *   <li>{@code "M10 螺母 单价"} → 空（M10 仅 3 位，交给向量/全文）</li>
     * </ul>
     */
    public static List<String> extractIdentifiers(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        Set<String> result = new LinkedHashSet<>();
        Matcher matcher = IDENTIFIER_TOKEN.matcher(query);
        while (matcher.find()) {
            String token = stripTrailingSeparators(matcher.group());
            if (token.length() < MIN_IDENTIFIER_LENGTH) {
                continue;
            }
            boolean hasLetter = false;
            boolean hasDigit = false;
            for (int i = 0; i < token.length(); i++) {
                char c = token.charAt(i);
                if (c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z') {
                    hasLetter = true;
                } else if (c >= '0' && c <= '9') {
                    hasDigit = true;
                }
            }
            if (hasLetter && hasDigit) {
                result.add(token);
            }
        }
        return List.copyOf(result);
    }

    private static String stripTrailingSeparators(String token) {
        int end = token.length();
        while (end > 0) {
            char c = token.charAt(end - 1);
            if (c == '.' || c == '_' || c == '/' || c == '-') {
                end--;
            } else {
                break;
            }
        }
        return token.substring(0, end);
    }

    private static void addList(Map<Long, ChunkStore.Hit> byId,
                                Map<String, List<Long>> lists,
                                String source, List<ChunkStore.Hit> hits) {
        if (hits == null || hits.isEmpty()) {
            return;
        }
        List<Long> ids = new ArrayList<>(hits.size());
        for (ChunkStore.Hit hit : hits) {
            if (hit == null) {
                continue;
            }
            ids.add(hit.chunkId());
            byId.putIfAbsent(hit.chunkId(), hit);
        }
        if (!ids.isEmpty()) {
            lists.put(source, ids);
        }
    }
}
