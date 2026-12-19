package com.procuremate.kb.service;

import com.procuremate.kb.config.KbProperties;
import com.procuremate.kb.infra.ChunkStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 混合检索核心单测（docs/04 4.6 在线检索步骤 ②③④、docs/08 T4.3）。
 *
 * <p>重点固定三件事：三路召回的触发条件、RRF 融合后的名次与顺序、
 * 查询里的编号 token 能被抽出来并真正触发编号路。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@Tag("unit")
class HybridRetrieverTest {

    private static final double EPS = 1e-12;

    @Mock
    private ChunkStore chunkStore;

    private KbProperties properties;
    private HybridRetriever retriever;

    @BeforeEach
    void setUp() {
        properties = new KbProperties();
        properties.setTopK(20);
        properties.setSimilarityThreshold(0.05);
        properties.setRrfK(60);
        retriever = new HybridRetriever(chunkStore, properties);
    }

    private static ChunkStore.Hit hit(long chunkId, double score) {
        return new ChunkStore.Hit(chunkId, 100L, 0, "content-" + chunkId, 1, 0, 10,
                "contract", "SUP0001", "MRO", score);
    }

    @Test
    @DisplayName("无编号、全文无命中时只走向量路，名次与分数按 RRF 公式输出")
    void retrievesVectorOnlyWhenNoTextOrIdentifierMatch() {
        List<String> docTypes = List.of("contract");
        when(chunkStore.search(any(float[].class), anyList(), any(), any(), anyInt(), anyDouble()))
                .thenReturn(List.of(hit(1, 0.9), hit(2, 0.8)));
        when(chunkStore.searchFullText(any(), anyList(), any(), any(), anyInt())).thenReturn(List.of());

        List<HybridRetriever.HybridHit> result =
                retriever.retrieve("  质量异议期是多久  ", new float[]{0.1f, 0.2f}, docTypes, "SUP0001", "MRO", 6);

        assertThat(result).extracting(h -> h.chunk().chunkId()).containsExactly(1L, 2L);
        assertThat(result.get(0).vectorRank()).isEqualTo(1);
        assertThat(result.get(0).fulltextRank()).isNull();
        assertThat(result.get(0).identifierRank()).isNull();
        assertThat(result.get(0).score()).isCloseTo(1.0 / 61, within(EPS));
        assertThat(result.get(1).vectorRank()).isEqualTo(2);
        assertThat(result.get(1).score()).isCloseTo(1.0 / 62, within(EPS));

        verify(chunkStore).search(any(float[].class), eq(docTypes), eq("SUP0001"), eq("MRO"), eq(6), eq(0.05));
        verify(chunkStore).searchFullText(eq("质量异议期是多久"), eq(docTypes), eq("SUP0001"), eq("MRO"), eq(6));
        verify(chunkStore, never()).searchIdentifiers(anyList(), anyList(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("向量与全文两路融合：双路都命中的切片排最前")
    void fusesVectorAndFulltextByRrf() {
        when(chunkStore.search(any(float[].class), anyList(), any(), any(), anyInt(), anyDouble()))
                .thenReturn(List.of(hit(1, 0.9), hit(2, 0.8)));
        when(chunkStore.searchFullText(any(), anyList(), any(), any(), anyInt()))
                .thenReturn(List.of(hit(2, 0.5), hit(3, 0.4)));

        List<HybridRetriever.HybridHit> result =
                retriever.retrieve("违约金 逾期", new float[]{0.1f}, List.of(), null, null, 6);

        assertThat(result).extracting(h -> h.chunk().chunkId()).containsExactly(2L, 1L, 3L);
        HybridRetriever.HybridHit both = result.get(0);
        assertThat(both.vectorRank()).isEqualTo(2);
        assertThat(both.fulltextRank()).isEqualTo(1);
        assertThat(both.identifierRank()).isNull();
        assertThat(both.score()).isCloseTo(1.0 / 62 + 1.0 / 61, within(EPS));
        verify(chunkStore, never()).searchIdentifiers(anyList(), anyList(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("查询含编号（如 HT-2025-001）时触发编号路，权重 2 把唯一命中顶到向量第 1 名之前")
    void identifierPathTriggersAndOutranksVector() {
        when(chunkStore.search(any(float[].class), anyList(), any(), any(), anyInt(), anyDouble()))
                .thenReturn(List.of(hit(1, 0.9)));
        when(chunkStore.searchFullText(any(), anyList(), any(), any(), anyInt())).thenReturn(List.of());
        when(chunkStore.searchIdentifiers(anyList(), anyList(), any(), any(), anyInt()))
                .thenReturn(List.of(hit(9, 1.0)));

        List<HybridRetriever.HybridHit> result =
                retriever.retrieve("合同 HT-2025-001 违约金", new float[]{0.1f}, List.of("contract"), "SUP0001", "MRO", 6);

        assertThat(result).extracting(h -> h.chunk().chunkId()).containsExactly(9L, 1L);
        assertThat(result.get(0).identifierRank()).isEqualTo(1);
        assertThat(result.get(0).vectorRank()).isNull();
        assertThat(result.get(0).score()).isCloseTo(2.0 / 61, within(EPS));
        assertThat(result.get(1).vectorRank()).isEqualTo(1);
        assertThat(result.get(1).score()).isCloseTo(1.0 / 61, within(EPS));

        verify(chunkStore).searchIdentifiers(eq(List.of("HT-2025-001")), eq(List.of("contract")),
                eq("SUP0001"), eq("MRO"), eq(6));
        verify(chunkStore).searchFullText(eq("合同 HT-2025-001 违约金"), eq(List.of("contract")),
                eq("SUP0001"), eq("MRO"), eq(6));
    }

    @Test
    @DisplayName("跨路重复的切片合并成一条：取首次元数据，两个名次都保留")
    void mergesCrossListDuplicateIntoOneFusedEntry() {
        when(chunkStore.search(any(float[].class), anyList(), any(), any(), anyInt(), anyDouble()))
                .thenReturn(List.of(hit(1, 0.9)));
        when(chunkStore.searchFullText(any(), anyList(), any(), any(), anyInt()))
                .thenReturn(List.of(hit(1, 0.4)));

        List<HybridRetriever.HybridHit> result =
                retriever.retrieve("质量异议期", new float[]{0.1f}, List.of(), null, null, 6);

        assertThat(result).hasSize(1);
        HybridRetriever.HybridHit only = result.get(0);
        assertThat(only.chunk().chunkId()).isEqualTo(1L);
        assertThat(only.vectorRank()).isEqualTo(1);
        assertThat(only.fulltextRank()).isEqualTo(1);
        assertThat(only.score()).isCloseTo(1.0 / 61 + 1.0 / 61, within(EPS));
    }

    @Test
    @DisplayName("三路全部为空时返回空列表")
    void returnsEmptyWhenAllPathsEmpty() {
        when(chunkStore.search(any(float[].class), anyList(), any(), any(), anyInt(), anyDouble()))
                .thenReturn(List.of());
        when(chunkStore.searchFullText(any(), anyList(), any(), any(), anyInt())).thenReturn(List.of());

        List<HybridRetriever.HybridHit> result =
                retriever.retrieve("违约金", new float[]{0.1f}, List.of(), null, null, 6);

        assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("结果截断到 topK；rrfK 非正时回退默认 60")
    void truncatesToTopKAndFallsBackToDefaultRrfK() {
        properties.setRrfK(0);
        when(chunkStore.search(any(float[].class), anyList(), any(), any(), anyInt(), anyDouble()))
                .thenReturn(List.of(hit(1, 0.9), hit(2, 0.8), hit(3, 0.7), hit(4, 0.6)));
        when(chunkStore.searchFullText(any(), anyList(), any(), any(), anyInt())).thenReturn(List.of());

        List<HybridRetriever.HybridHit> result =
                retriever.retrieve("违约金", new float[]{0.1f}, List.of(), null, null, 2);

        assertThat(result).extracting(h -> h.chunk().chunkId()).containsExactly(1L, 2L);
        assertThat(result.get(0).score()).isCloseTo(1.0 / 61, within(EPS));
        assertThat(result.get(1).score()).isCloseTo(1.0 / 62, within(EPS));
    }

    @Test
    @DisplayName("queryVector 为 null 时跳过向量路，只走全文路")
    void skipsVectorPathWhenQueryVectorIsNull() {
        when(chunkStore.searchFullText(any(), anyList(), any(), any(), anyInt()))
                .thenReturn(List.of(hit(5, 0.3)));

        List<HybridRetriever.HybridHit> result =
                retriever.retrieve("质量异议期", null, List.of(), null, null, 6);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).vectorRank()).isNull();
        assertThat(result.get(0).fulltextRank()).isEqualTo(1);
        assertThat(result.get(0).score()).isCloseTo(1.0 / 61, within(EPS));
        verify(chunkStore, never()).search(any(float[].class), anyList(), any(), any(), anyInt(), anyDouble());
    }

    @Test
    @DisplayName("编号抽取：从中文混合文本里抽出合同号与供应商编码，按出现顺序去重")
    void extractsMixedIdentifiersInOrder() {
        assertThat(HybridRetriever.extractIdentifiers("请查 HT-2025-001 与 SUP0001 的违约金。"))
                .containsExactly("HT-2025-001", "SUP0001");
        assertThat(HybridRetriever.extractIdentifiers("Q/ABC-001 与 Q/ABC-001、CAP_0402。"))
                .containsExactly("Q/ABC-001", "CAP_0402");
        assertThat(HybridRetriever.extractIdentifiers("HT-2025-001.")).containsExactly("HT-2025-001");
        assertThat(HybridRetriever.extractIdentifiers("ISO14001 环境管理体系")).containsExactly("ISO14001");
    }

    @Test
    @DisplayName("编号抽取：短 token、纯数字、纯中文与空白都不算编号")
    void ignoresNonIdentifiers() {
        assertThat(HybridRetriever.extractIdentifiers("M10 螺母 单价")).isEmpty();
        assertThat(HybridRetriever.extractIdentifiers("2026-12-01 的采购")).isEmpty();
        assertThat(HybridRetriever.extractIdentifiers("采购-2026")).isEmpty();
        assertThat(HybridRetriever.extractIdentifiers("质量异议期是多久")).isEmpty();
        assertThat(HybridRetriever.extractIdentifiers(null)).isEmpty();
        assertThat(HybridRetriever.extractIdentifiers("   ")).isEmpty();
    }
}
