package com.procuremate.kb.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * RRF 融合纯函数单测（docs/04 4.6 在线检索步骤 ④、docs/06 6.4 rrf-k=60）。
 *
 * <p>固定四件事：公式 {weight/(k+rank)}、名次从 1 起、同一路重复只计首次、
 * 同分按 chunkId 升序稳定排序。
 */
@Tag("unit")
class RrfFusionTest {

    private static final double EPS = 1e-12;

    @Test
    @DisplayName("两路融合：双路命中排最前，分差按公式精确计算")
    void fusesTwoListsByFormula() {
        Map<String, List<Long>> lists = new LinkedHashMap<>();
        lists.put("vector", List.of(1L, 2L));
        lists.put("fulltext", List.of(2L, 3L));
        Map<String, Double> weights = Map.of("vector", 1.0, "fulltext", 1.0);

        List<RrfFusion.Fused> fused = RrfFusion.fuse(lists, weights, 60);

        assertThat(fused).extracting(RrfFusion.Fused::chunkId).containsExactly(2L, 1L, 3L);
        // chunk 2：vector 第 2 名 + fulltext 第 1 名
        assertThat(fused.get(0).score()).isCloseTo(1.0 / 62 + 1.0 / 61, within(EPS));
        assertThat(fused.get(0).ranks()).containsEntry("vector", 2).containsEntry("fulltext", 1);
        assertThat(fused.get(1).score()).isCloseTo(1.0 / 61, within(EPS));
        assertThat(fused.get(2).score()).isCloseTo(1.0 / 62, within(EPS));
        assertThat(fused.get(2).ranks()).containsEntry("fulltext", 2);
    }

    @Test
    @DisplayName("权重只影响对应路：编号路权重 2 能把唯一编号命中顶到向量第 1 名之前")
    void weightLiftsIdentifierSource() {
        Map<String, List<Long>> lists = new LinkedHashMap<>();
        lists.put("vector", List.of(1L));
        lists.put("identifier", List.of(2L));
        Map<String, Double> weights = Map.of("vector", 1.0, "identifier", 2.0);

        List<RrfFusion.Fused> fused = RrfFusion.fuse(lists, weights, 60);

        assertThat(fused).extracting(RrfFusion.Fused::chunkId).containsExactly(2L, 1L);
        assertThat(fused.get(0).score()).isCloseTo(2.0 / 61, within(EPS));
        assertThat(fused.get(1).score()).isCloseTo(1.0 / 61, within(EPS));
    }

    @Test
    @DisplayName("同一路内重复 chunkId 只按第一次名次计分，但重复项仍占据列表位置")
    void duplicateWithinOneListCountsOnceAtFirstRank() {
        Map<String, List<Long>> lists = Map.of("vector", List.of(1L, 1L, 2L));

        List<RrfFusion.Fused> fused = RrfFusion.fuse(lists, Map.of(), 60);

        assertThat(fused).extracting(RrfFusion.Fused::chunkId).containsExactly(1L, 2L);
        assertThat(fused.get(0).score()).isCloseTo(1.0 / 61, within(EPS));
        // 2 在列表下标 2（第 3 名），重复的 1 不会让 2 提前到第 2 名
        assertThat(fused.get(1).score()).isCloseTo(1.0 / 63, within(EPS));
        assertThat(fused.get(0).ranks()).containsExactly(Map.entry("vector", 1));
        assertThat(fused.get(1).ranks()).containsExactly(Map.entry("vector", 3));
    }

    @Test
    @DisplayName("同分时按 chunkId 升序，结果与输入顺序无关")
    void tieBreaksByChunkIdAscending() {
        Map<String, List<Long>> lists = new LinkedHashMap<>();
        lists.put("vector", List.of(5L));
        lists.put("fulltext", List.of(3L));

        List<RrfFusion.Fused> fused = RrfFusion.fuse(lists, Map.of(), 60);

        assertThat(fused).extracting(RrfFusion.Fused::chunkId).containsExactly(3L, 5L);
        assertThat(fused.get(0).score()).isCloseTo(fused.get(1).score(), within(EPS));
    }

    @Test
    @DisplayName("未配置权重的路默认按 1.0 计")
    void missingWeightDefaultsToOne() {
        Map<String, List<Long>> lists = Map.of("vector", List.of(7L));

        List<RrfFusion.Fused> fused = RrfFusion.fuse(lists, null, 60);

        assertThat(fused).hasSize(1);
        assertThat(fused.get(0).score()).isCloseTo(1.0 / 61, within(EPS));
    }

    @Test
    @DisplayName("空输入与 null 列表返回空结果，不抛异常")
    void emptyInputsReturnEmpty() {
        assertThat(RrfFusion.fuse(Map.of(), Map.of(), 60)).isEmpty();
        assertThat(RrfFusion.fuse(null, Map.of(), 60)).isEmpty();

        Map<String, List<Long>> lists = new LinkedHashMap<>();
        lists.put("vector", null);
        lists.put("fulltext", List.of());
        assertThat(RrfFusion.fuse(lists, Map.of(), 60)).isEmpty();
    }

    @Test
    @DisplayName("k 非正数是编程错误，直接抛 IllegalArgumentException")
    void nonPositiveKRejected() {
        assertThatThrownBy(() -> RrfFusion.fuse(Map.of("vector", List.of(1L)), Map.of(), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RrfFusion.fuse(Map.of("vector", List.of(1L)), Map.of(), -5))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
