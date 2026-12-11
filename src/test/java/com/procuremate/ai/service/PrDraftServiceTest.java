package com.procuremate.ai.service;

import com.procuremate.ai.AiScene;
import com.procuremate.ai.api.dto.PrDraftView;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.config.ModelKey;
import com.procuremate.ai.config.PromptLoader;
import com.procuremate.ai.config.TokenMeterAdvisor;
import com.procuremate.ai.domain.AiCallLog;
import com.procuremate.ai.structured.PrDraftModel;
import com.procuremate.ai.tool.ErpTools;
import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.inbound.service.InventoryService;
import com.procuremate.mdm.api.dto.ItemView;
import com.procuremate.mdm.api.dto.PriceStats;
import com.procuremate.mdm.service.MdmService;
import com.procuremate.po.service.PoService;
import com.procuremate.pr.service.PrService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;

import java.math.BigDecimal;
import java.time.LocalDate;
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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code PR_DRAFT} 编排单测（T3.1）。
 *
 * <p>重点不是复述解析规则（{@link com.procuremate.ai.structured.PrDraftParserTest} 已覆盖），
 * 而是三条编排承诺：
 * <ol>
 *   <li>没配 Key 时如实走规则并标 {@code fallback=true}；</li>
 *   <li>配了 Key 但两次都解析不出来时**报错**，不静默返回空草稿；</li>
 *   <li>模型编造的物料编码/非法数量必须被拦下来，不能流进 PR 明细。</li>
 * </ol>
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class PrDraftServiceTest {

    private static final String ITEM_CODE = "CAP-0402-10UF-25V";

    @Mock
    private MdmService mdmService;
    @Mock
    private AiGate gate;
    @Mock
    private PromptLoader promptLoader;
    @Mock
    private ModelKey modelKey;
    @Mock
    private ChatClient chatClient;
    @Mock
    private ChatClient.ChatClientRequestSpec requestSpec;
    @Mock
    private ChatClient.CallResponseSpec responseSpec;
    @Mock
    private TokenMeterAdvisor meter;
    @Mock
    private AiProperties properties;

    private PrDraftService service;

    @BeforeEach
    void setUp() {
        ErpTools erpTools = new ErpTools(mdmService, mock(InventoryService.class),
                mock(PrService.class), mock(PoService.class));
        service = new PrDraftService(mdmService, gate, promptLoader, modelKey, chatClient,
                meter, properties, erpTools);

        AiGate.Lease lease = mock(AiGate.Lease.class);
        lenient().when(gate.enter(any(), any(), anyString())).thenReturn(lease);
        lenient().when(meter.newLog(any(), anyString(), anyString())).thenReturn(new AiCallLog());
        lenient().when(promptLoader.get(AiScene.PR_DRAFT)).thenReturn("system");
        lenient().when(properties.getModelName()).thenReturn("deepseek-chat");
    }

    // ---------------------------------------------------------------- 规则路径

    @Test
    @DisplayName("没配 Key：走规则解析，结果标 fallback=true 并补历史价")
    void fallsBackToRulesWithoutKey() {
        when(modelKey.configured()).thenReturn(false);
        stubCatalog();
        when(mdmService.priceStats(anyString(), anyInt())).thenReturn(priceStats(new BigDecimal("0.0810")));

        PrDraftView view = service.draft("采购 D04 200个 0402 10UF 25V 电容");

        assertThat(view.deptCode()).isEqualTo("D04");
        assertThat(view.modelTrace().fallback()).isTrue();
        assertThat(view.modelTrace().toolCalls()).isEqualTo(1);
        assertThat(view.needMoreInfo()).isEmpty();
        assertThat(view.lines()).hasSize(1);
        PrDraftView.DraftLine line = view.lines().get(0);
        assertThat(line.itemCode()).isEqualTo(ITEM_CODE);
        assertThat(line.qty()).isEqualTo("200");
        assertThat(line.unit()).isEqualTo("PCS");
        assertThat(line.estPrice()).isEqualByComparingTo("0.0810");
    }

    @Test
    @DisplayName("规则路径：历史价查不到时保留行但不给预估价")
    void rulePathToleratesMissingPrice() {
        when(modelKey.configured()).thenReturn(false);
        stubCatalog();
        when(mdmService.priceStats(anyString(), anyInt())).thenThrow(new IllegalStateException("no data"));

        PrDraftView view = service.draft("200个 0402 10UF 25V 电容");

        assertThat(view.lines()).hasSize(1);
        assertThat(view.lines().get(0).itemCode()).isEqualTo(ITEM_CODE);
        assertThat(view.lines().get(0).estPrice()).isNull();
        assertThat(view.modelTrace().toolCalls()).isZero();
    }

    // ---------------------------------------------------------------- 模型路径

    @Test
    @DisplayName("模型两次都失败：抛 90003，不返回空草稿，并记一次失败日志")
    void throwsParseFailedAfterTwoAttempts() {
        when(modelKey.configured()).thenReturn(true);
        stubChatChain();
        when(requestSpec.call()).thenThrow(new RuntimeException("bad json"), new RuntimeException("still bad"));

        assertThatThrownBy(() -> service.draft("买点电容"))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    BizException err = (BizException) e;
                    assertThat(err.getErrorCode()).isEqualTo(ErrorCode.AI_PARSE_FAILED);
                    assertThat(err.getMessage()).contains("无法解析");
                });

        verify(requestSpec, times(2)).call();
        verify(meter).recordFailure(any(), org.mockito.ArgumentMatchers.eq(ErrorCode.AI_PARSE_FAILED.code()),
                anyLong());
    }

    @Test
    @DisplayName("第一次失败第二次成功：重试生效，fallback=false")
    void retriesOnceThenSucceeds() {
        when(modelKey.configured()).thenReturn(true);
        stubChatChain();
        when(requestSpec.call()).thenThrow(new RuntimeException("bad json")).thenReturn(responseSpec);
        doReturn(model(new PrDraftModel.DraftLine(ITEM_CODE, "贴片电容", "200", "PCS", "0.0810", 0.95)))
                .when(responseSpec).entity(PrDraftModel.class);

        PrDraftView view = service.draft("200个 0402 10UF 25V 电容");

        assertThat(view.modelTrace().fallback()).isFalse();
        assertThat(view.lines()).hasSize(1);
        assertThat(view.lines().get(0).itemCode()).isEqualTo(ITEM_CODE);
        verify(requestSpec, times(2)).call();
    }

    @Test
    @DisplayName("模型编造的编码一律置空并要求重选，绝不流进 PR 明细")
    void rejectsHallucinatedItemCode() {
        when(modelKey.configured()).thenReturn(true);
        stubCatalog();
        stubChatChain();
        doReturn(model(new PrDraftModel.DraftLine("CAP-0402-10UF-50V", "贴片电容", "200", "PCS", "0.0810", 0.9)))
                .when(responseSpec).entity(PrDraftModel.class);

        PrDraftView view = service.draft("200个 0402 10UF 50V 电容");

        assertThat(view.lines().get(0).itemCode()).isNull();
        assertThat(view.needMoreInfo()).anyMatch(s -> s.contains("不存在"));
    }

    @Test
    @DisplayName("数量非正数：置空并提示确认")
    void rejectsNonPositiveQty() {
        when(modelKey.configured()).thenReturn(true);
        stubCatalog();
        stubChatChain();
        doReturn(model(new PrDraftModel.DraftLine(ITEM_CODE, "贴片电容", "-5", "PCS", "0.0810", 0.9)))
                .when(responseSpec).entity(PrDraftModel.class);

        PrDraftView view = service.draft("买点电容");

        assertThat(view.lines().get(0).qty()).isNull();
        assertThat(view.needMoreInfo()).anyMatch(s -> s.contains("不是有效正数"));
    }

    @Test
    @DisplayName("模型返回空行时给出「未能识别」而不是空白响应")
    void reportsEmptyModelLines() {
        when(modelKey.configured()).thenReturn(true);
        stubChatChain();
        doReturn(new PrDraftModel("D04", "2026-12-31", List.of(), List.of()))
                .when(responseSpec).entity(PrDraftModel.class);

        PrDraftView view = service.draft("随便说点什么");

        assertThat(view.lines()).isEmpty();
        assertThat(view.needMoreInfo()).contains("未能识别物料，请手动填写");
        assertThat(view.expectDate()).isEqualTo(LocalDate.of(2026, 12, 31));
    }

    // ---------------------------------------------------------------- 闸门

    @Test
    @DisplayName("闸门拒绝（超长等）直接透传，不消耗模型调用")
    void gateRejectionPropagates() {
        when(gate.enter(any(), any(), anyString()))
                .thenThrow(new BizException(ErrorCode.AI_INPUT_TOO_LONG));

        assertThatThrownBy(() -> service.draft("x".repeat(3000)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                        .isEqualTo(ErrorCode.AI_INPUT_TOO_LONG));
        verify(chatClient, times(0)).prompt();
    }

    // ---------------------------------------------------------------- 夹具

    private void stubCatalog() {
        ItemView item = new ItemView(181L, ITEM_CODE, "贴片电容 0402 10UF 25V X5R",
                "容值10UF 耐压25V 介质X5R 精度±10% 封装0402", "ELEC-PAS-CAP", "PCS",
                new BigDecimal("500"), true, null);
        PageResult<ItemView> first = PageResult.of(List.of(item), 1, 1, 100);
        PageResult<ItemView> second = PageResult.of(List.of(), 1, 2, 100);
        when(mdmService.items(any(), any(), any(), any(PageQuery.class), any()))
                .thenReturn(first, second);
    }

    private void stubChatChain() {
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.toolCallbacks(any(ToolCallback[].class))).thenReturn(requestSpec);
        when(requestSpec.advisors(any(Consumer.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(responseSpec);
    }

    private static PrDraftModel model(PrDraftModel.DraftLine line) {
        return new PrDraftModel("D04", "2026-12-31", List.of(line), List.of());
    }

    private static PriceStats priceStats(BigDecimal lastPrice) {
        return new PriceStats(ITEM_CODE, 12, lastPrice, lastPrice, lastPrice, lastPrice,
                LocalDate.of(2026, 11, 20), 3);
    }
}
