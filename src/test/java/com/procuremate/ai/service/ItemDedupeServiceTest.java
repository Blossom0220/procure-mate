package com.procuremate.ai.service;

import com.procuremate.ai.AiScene;
import com.procuremate.ai.api.dto.DedupeRequest;
import com.procuremate.ai.api.dto.DedupeView;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.config.ModelKey;
import com.procuremate.ai.config.PromptLoader;
import com.procuremate.ai.config.TokenMeterAdvisor;
import com.procuremate.ai.domain.AiCallLog;
import com.procuremate.ai.infra.ItemVectorStore;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.kb.embedding.EmbeddingPort;
import com.procuremate.mdm.domain.MdmItem;
import com.procuremate.mdm.infra.MdmItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClient.CallResponseSpec;
import org.springframework.ai.chat.client.ChatClient.ChatClientRequestSpec;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code ITEM_DEDUPE} 编排单测（T3.2）。
 *
 * <p>覆盖的是编排承诺而不是向量算法本身：
 * <ol>
 *   <li>向量不可用返回**空候选 + degraded**，不能假装"没有相似物料"；</li>
 *   <li>没有 Key 时如实降级为相似度列表，{@code verdict} 保持 null；</li>
 *   <li>模型裁决必须被过滤（编造编码丢弃、非法 verdict 置 null、漏判保持 null）；</li>
 *   <li>模型两次失败**不抛错**，仍给出相似度列表；</li>
 *   <li>召回结果按相似度下限过滤、顺序稳定。</li>
 * </ol>
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class ItemDedupeServiceTest {

    @Mock
    private ItemVectorStore vectorStore;
    @Mock
    private EmbeddingPort embedding;
    @Mock
    private MdmItemRepository itemRepository;
    @Mock
    private PromptLoader promptLoader;
    @Mock
    private ChatClient chatClient;
    @Mock
    private ChatClientRequestSpec requestSpec;
    @Mock
    private CallResponseSpec responseSpec;
    @Mock
    private TokenMeterAdvisor meter;
    @Mock
    private AiGate gate;
    @Mock
    private AiProperties properties;
    @Mock
    private ModelKey modelKey;

    private ItemDedupeService service;

    @BeforeEach
    void setUp() {
        service = new ItemDedupeService(vectorStore, embedding, itemRepository, promptLoader,
                chatClient, meter, gate, properties, modelKey, 0.25);

        AiGate.Lease lease = mock(AiGate.Lease.class);
        lenient().when(gate.enter(any(), any(), anyString())).thenReturn(lease);
        lenient().when(meter.newLog(any(), anyString(), anyString())).thenReturn(new AiCallLog());
        lenient().when(promptLoader.get(AiScene.ITEM_DEDUPE)).thenReturn("system");
        lenient().when(properties.getModelName()).thenReturn("deepseek-chat");
        lenient().when(embedding.available()).thenReturn(true);
        lenient().when(embedding.embed(anyString())).thenReturn(new float[]{1.0f, 0.0f});
        lenient().when(itemRepository.count()).thenReturn(2L);
        lenient().when(vectorStore.count()).thenReturn(2);
    }

    // ---------------------------------------------------------------- 降级

    @Test
    @DisplayName("向量化不可用：返回空候选且 degraded=true，不去问模型")
    void returnsEmptyWhenEmbeddingUnavailable() {
        when(embedding.available()).thenReturn(false);

        DedupeView view = service.dedupe(new DedupeRequest("贴片电容", "0402 10uF"));

        assertThat(view.candidates()).isEmpty();
        assertThat(view.degraded()).isTrue();
        verify(modelKey, never()).configured();
    }

    @Test
    @DisplayName("召回为空：返回空候选且 degraded=false（确实查过，只是没有像的）")
    void returnsEmptyWhenNoRecallHit() {
        when(vectorStore.search(any(), anyInt())).thenReturn(List.of());

        DedupeView view = service.dedupe(new DedupeRequest("完全不存在的物料", "XX-999"));

        assertThat(view.candidates()).isEmpty();
        assertThat(view.degraded()).isFalse();
    }

    @Test
    @DisplayName("没有 Key：只给相似度，verdict 保持 null 且 degraded=true")
    void degradesToSimilarityWithoutKey() {
        when(vectorStore.search(any(), anyInt()))
                .thenReturn(List.of(new ItemVectorStore.Hit(11L, 0.9312)));
        when(itemRepository.findAllById(List.of(11L))).thenReturn(List.of(item(11L, "CAP-A")));
        when(modelKey.configured()).thenReturn(false);

        DedupeView view = service.dedupe(new DedupeRequest("贴片电容", "0402 10uF"));

        assertThat(view.degraded()).isTrue();
        assertThat(view.candidates()).hasSize(1);
        DedupeView.Candidate candidate = view.candidates().get(0);
        assertThat(candidate.itemCode()).isEqualTo("CAP-A");
        assertThat(candidate.similarity()).isEqualByComparingTo(new BigDecimal("0.9312"));
        assertThat(candidate.verdict()).isNull();
    }

    // ---------------------------------------------------------------- 模型裁决

    @Test
    @DisplayName("有 Key：合并模型裁决，顺序仍按相似度")
    void mergesModelVerdictsInScoreOrder() {
        stubCandidates();
        when(modelKey.configured()).thenReturn(true);
        stubChat(new ItemDedupeService.DedupeModel(List.of(
                new ItemDedupeService.DedupeModel.Candidate("CAP-B", "SUBSTITUTE", "耐压不同"),
                new ItemDedupeService.DedupeModel.Candidate("CAP-A", "SAME", "封装容值一致"))));

        DedupeView view = service.dedupe(new DedupeRequest("贴片电容", "0402 10uF 25V"));

        assertThat(view.degraded()).isFalse();
        assertThat(view.candidates()).extracting(DedupeView.Candidate::itemCode)
                .containsExactly("CAP-A", "CAP-B");
        assertThat(view.candidates().get(0).verdict()).isEqualTo("SAME");
        assertThat(view.candidates().get(0).reason()).isEqualTo("封装容值一致");
        assertThat(view.candidates().get(1).verdict()).isEqualTo("SUBSTITUTE");
    }

    @Test
    @DisplayName("模型编造的编码被丢弃，非法 verdict 置 null，漏判的候选保持 null")
    void filtersFabricatedAndIllegalVerdicts() {
        stubCandidates();
        when(modelKey.configured()).thenReturn(true);
        stubChat(new ItemDedupeService.DedupeModel(List.of(
                new ItemDedupeService.DedupeModel.Candidate("CAP-NOT-EXIST", "SAME", "编的"),
                new ItemDedupeService.DedupeModel.Candidate("CAP-A", "几乎一样", "说不清"))));

        DedupeView view = service.dedupe(new DedupeRequest("贴片电容", "0402 10uF"));

        assertThat(view.candidates()).extracting(DedupeView.Candidate::itemCode)
                .containsExactly("CAP-A", "CAP-B");
        assertThat(view.candidates().get(0).verdict()).isNull();
        // CAP-B 模型没提，保持 null，不能被当成 DIFFERENT。
        assertThat(view.candidates().get(1).verdict()).isNull();
        assertThat(view.candidates().get(1).reason()).isNull();
    }

    @Test
    @DisplayName("模型两次失败：不抛错，降级为相似度列表并记录失败")
    void degradesWhenModelFailsTwice() {
        stubCandidates();
        when(modelKey.configured()).thenReturn(true);
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.advisors(any(Consumer.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenThrow(new RuntimeException("bad json"))
                .thenThrow(new RuntimeException("still bad"));

        DedupeView view = service.dedupe(new DedupeRequest("贴片电容", "0402 10uF"));

        assertThat(view.candidates()).hasSize(2);
        assertThat(view.candidates()).allSatisfy(c -> assertThat(c.verdict()).isNull());
        verify(requestSpec, times(2)).call();
        verify(meter).recordFailure(any(), anyString(), anyLong());
    }

    // ---------------------------------------------------------------- 召回细节

    @Test
    @DisplayName("低于相似度下限的候选被过滤")
    void filtersCandidatesBelowThreshold() {
        when(vectorStore.search(any(), anyInt())).thenReturn(List.of(
                new ItemVectorStore.Hit(11L, 0.9100),
                new ItemVectorStore.Hit(12L, 0.1000)));
        // 相似度过滤发生在补名称之前，所以只有 11 号会去查主数据。
        when(itemRepository.findAllById(List.of(11L))).thenReturn(List.of(item(11L, "CAP-A")));
        when(modelKey.configured()).thenReturn(false);

        DedupeView view = service.dedupe(new DedupeRequest("贴片电容", "0402"));

        assertThat(view.candidates()).extracting(DedupeView.Candidate::itemCode)
                .containsExactly("CAP-A");
    }

    @Test
    @DisplayName("向量条数与主数据不一致时懒回填")
    void lazilyRebuildsVectorsWhenOutOfSync() {
        when(itemRepository.count()).thenReturn(10L);
        when(vectorStore.count()).thenReturn(3);
        when(itemRepository.findAll()).thenReturn(List.of(item(11L, "CAP-A")));
        when(vectorStore.search(any(), anyInt())).thenReturn(List.of());

        service.dedupe(new DedupeRequest("贴片电容", "0402"));

        verify(vectorStore).clear();
        ArgumentCaptor<List<ItemVectorStore.Row>> captor = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).upsertAll(captor.capture());
        assertThat(captor.getValue()).hasSize(1);
    }

    @Test
    @DisplayName("向量已同步时不重建")
    void skipsRebuildWhenInSync() {
        when(vectorStore.search(any(), anyInt())).thenReturn(List.of());

        service.dedupe(new DedupeRequest("贴片电容", "0402"));

        verify(vectorStore, never()).clear();
    }

    @Test
    @DisplayName("向量化不可用时重建接口报 80002 而不是静默成功")
    void rebuildFailsWhenEmbeddingUnavailable() {
        when(embedding.available()).thenReturn(false);

        assertThatThrownBy(() -> service.rebuildVectors())
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                        .isEqualTo(ErrorCode.INDEX_FAILED));
    }

    // ---------------------------------------------------------------- 夹具

    private void stubCandidates() {
        when(vectorStore.search(any(), anyInt())).thenReturn(List.of(
                new ItemVectorStore.Hit(11L, 0.9412),
                new ItemVectorStore.Hit(12L, 0.7203)));
        when(itemRepository.findAllById(List.of(11L, 12L)))
                .thenReturn(List.of(item(11L, "CAP-A"), item(12L, "CAP-B")));
    }

    private void stubChat(ItemDedupeService.DedupeModel model) {
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.advisors(any(Consumer.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(responseSpec);
        doReturn(model).when(responseSpec).entity(ItemDedupeService.DedupeModel.class);
    }

    private static MdmItem item(long id, String code) {
        MdmItem item = new MdmItem();
        item.setId(id);
        item.setCode(code);
        item.setName("贴片电容");
        item.setSpec("0402 10uF 25V");
        item.setUnit("PCS");
        return item;
    }
}
