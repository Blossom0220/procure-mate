package com.procuremate.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.procuremate.ai.AiScene;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.config.ModelKey;
import com.procuremate.ai.config.PromptLoader;
import com.procuremate.ai.config.TokenMeterAdvisor;
import com.procuremate.ai.domain.AiCallLog;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.mdm.service.MdmService;
import com.procuremate.sourcing.api.dto.ComparisonView;
import com.procuremate.sourcing.service.SourcingService;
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
import java.time.LocalDate;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * B15b 比价推荐编排单测（T5.2 / docs/04 S-3）。
 *
 * <p>核心断言：
 * <ol>
 *   <li>无有效报价 40003 → 90007（HTTP 200），不调用模型；</li>
 *   <li>未配置 Key 时返回规则最优 + 模板化理由/风险；</li>
 *   <li>供应商永远由规则决定，模型返回不一致的 supplierCode 必须丢弃并
 *       记录 {@code ai_call_log.detail}；</li>
 *   <li>模型两次失败/输出缺字段时降级为规则结论，记录 90003 失败日志。</li>
 * </ol>
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class SourcingRecommendServiceTest {

    @Mock
    private SourcingService sourcingService;
    @Mock
    private MdmService mdmService;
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

    private final ObjectMapper objectMapper = new ObjectMapper();
    private SourcingRecommendService service;
    private AiCallLog logRow;

    @BeforeEach
    void setUp() {
        service = new SourcingRecommendService(sourcingService, mdmService, promptLoader, chatClient,
                meter, gate, properties, modelKey, objectMapper);
        logRow = new AiCallLog();
        AiGate.Lease lease = mock(AiGate.Lease.class);
        lenient().when(gate.enter(any(), any(), anyString())).thenReturn(lease);
        lenient().when(meter.newLog(any(), anyString(), anyString())).thenReturn(logRow);
        lenient().when(promptLoader.get(AiScene.SOURCING_RECOMMEND)).thenReturn("system");
        lenient().when(properties.getModelName()).thenReturn("deepseek-chat");
        lenient().when(modelKey.configured()).thenReturn(false);
        lenient().when(chatClient.prompt()).thenReturn(requestSpec);
        lenient().when(requestSpec.system(anyString())).thenReturn(requestSpec);
        lenient().when(requestSpec.user(anyString())).thenReturn(requestSpec);
        lenient().when(requestSpec.advisors(any(Consumer.class))).thenReturn(requestSpec);
        lenient().when(requestSpec.call()).thenReturn(responseSpec);
    }

    // ---------------------------------------------------------------- 规则选优与降级

    @Test
    @DisplayName("规则最优：加权分最高者胜出（即使单价不是最低）")
    void choosesHighestWeightedQuote() {
        stubComparison(view(
                item("CAP-1", "贴片电容", "100", "0.0810",
                        quote("SUP0002", "供应商2", "0.0810", 10, "99.05", "0.9500", "0.9800", true),
                        quote("SUP0001", "供应商1", "0.0800", 20, "89.05", "0.9000", "0.9500", false))));

        ComparisonView.AiRecommendation result = service.recommend(201L);

        assertThat(result.supplierCode()).isEqualTo("SUP0002");
        assertThat(result.scoreDetail().price()).isEqualByComparingTo("100.00");
        assertThat(result.scoreDetail().delivery()).isEqualByComparingTo("100.00");
        assertThat(result.scoreDetail().quality()).isEqualByComparingTo("98.00");
        assertThat(result.scoreDetail().weighted()).isEqualByComparingTo("99.05");
        assertThat(result.reason()).contains("CAP-1", "加权分 99.05", "95.00%", "98.00%");
        assertThat(result.risk()).isEqualTo("无");
        verify(chatClient, never()).prompt();
    }

    @Test
    @DisplayName("无 Key 且推荐者单价/交期都不是最优：模板风险提示价格与交期差距")
    void fallbackRiskMentionsPriceAndLeadGaps() {
        stubComparison(view(
                item("CAP-1", "贴片电容", "100", "0.0800",
                        quote("SUP0001", "供应商1", "0.0800", 10, "87.50", "0.5000", "0.5000", false),
                        quote("SUP0002", "供应商2", "0.0810", 20, "91.05", "1.0000", "1.0000", true))));

        ComparisonView.AiRecommendation result = service.recommend(201L);

        assertThat(result.supplierCode()).isEqualTo("SUP0002");
        assertThat(result.scoreDetail().weighted()).isEqualByComparingTo("91.05");
        assertThat(result.risk()).contains("单价高于行内最低价 1.25%", "交期比行内最短交期长 10 天");
        assertThat(result.reason()).contains("0.0810", "行内最低价为 0.0800", "行内最短交期为 10 天");
    }

    @Test
    @DisplayName("多物料：取全部有效报价中加权分最高者，而不是只看第一行")
    void multiItemPicksOverallBest() {
        stubComparison(view(
                item("ITEM-A", "物料A", "10", "0.1000",
                        quote("SUP0001", "供应商1", "0.1000", 10, "98.00", "0.9000", "0.9500", true)),
                item("ITEM-B", "物料B", "20", "0.2000",
                        quote("SUP0003", "供应商3", "0.2000", 10, "99.75", "0.9900", "0.9900", true))));

        ComparisonView.AiRecommendation result = service.recommend(201L);

        assertThat(result.supplierCode()).isEqualTo("SUP0003");
        assertThat(result.reason()).contains("ITEM-B");
        assertThat(result.scoreDetail().weighted()).isEqualByComparingTo("99.75");
    }

    @Test
    @DisplayName("加权分相同：按供应商编码升序取第一个")
    void tieBreakBySupplierCode() {
        stubComparison(view(
                item("ITEM-A", "物料A", "10", "1.0000",
                        quote("SUP0002", "供应商2", "1.0000", 10, "100.00", "1.0000", "1.0000", true)),
                item("ITEM-B", "物料B", "20", "1.0000",
                        quote("SUP0001", "供应商1", "1.0000", 10, "100.00", "1.0000", "1.0000", true))));

        ComparisonView.AiRecommendation result = service.recommend(201L);

        assertThat(result.supplierCode()).isEqualTo("SUP0001");
        assertThat(result.reason()).contains("ITEM-B");
    }

    @Test
    @DisplayName("无可推荐数据：40003 转 90007，不调用模型")
    void mapsNoValidQuoteTo90007() {
        when(sourcingService.comparison(201L))
                .thenThrow(new BizException(ErrorCode.NO_VALID_QUOTE, "所有报价均已过期，请重新询价", null));

        assertThatThrownBy(() -> service.recommend(201L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    BizException err = (BizException) e;
                    assertThat(err.getErrorCode()).isEqualTo(ErrorCode.AI_NO_DATA);
                    assertThat(err.getMessage()).contains("无有效报价");
                });
        verify(chatClient, never()).prompt();
        verify(modelKey, never()).configured();
        verify(gate).enter(any(), eq(AiScene.SOURCING_RECOMMEND), contains("rfqId=201"));
    }

    @Test
    @DisplayName("RFQ 不存在：10004 原样透传")
    void passesThroughRfqNotFound() {
        when(sourcingService.comparison(999L)).thenThrow(new BizException(ErrorCode.NOT_FOUND));

        assertThatThrownBy(() -> service.recommend(999L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
        verify(chatClient, never()).prompt();
    }

    @Test
    @DisplayName("rfqId 非法：直接 10001，不进闸门")
    void rejectsInvalidRfqId() {
        assertThatThrownBy(() -> service.recommend(0L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        verify(gate, never()).enter(any(), any(), anyString());
    }

    // ---------------------------------------------------------------- 模型路径

    @Test
    @DisplayName("模型返回一致 supplierCode：采用模型理由与风险，记录成功日志")
    void usesModelReasonWhenSupplierMatches() {
        stubComparison(view(
                item("CAP-1", "贴片电容", "100", "0.0810",
                        quote("SUP0002", "供应商2", "0.0810", 10, "99.05", "0.9500", "0.9800", true))));
        when(modelKey.configured()).thenReturn(true);
        when(responseSpec.entity(SourcingRecommendService.RecommendModel.class))
                .thenReturn(new SourcingRecommendService.RecommendModel(" SUP0002 ", "价格有优势，履约稳定。", "交期需与产线确认。"));

        ComparisonView.AiRecommendation result = service.recommend(201L);

        assertThat(result.supplierCode()).isEqualTo("SUP0002");
        assertThat(result.reason()).isEqualTo("价格有优势，履约稳定。");
        assertThat(result.risk()).isEqualTo("交期需与产线确认。");
        assertThat(logRow.getIsSuccess()).isTrue();
        assertThat(logRow.getLatencyMs()).isNotNull();
        verify(meter).save(logRow);
        verify(meter, never()).recordFailure(any(), anyString(), anyLong());
        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).user(userCaptor.capture());
        assertThat(userCaptor.getValue()).contains("recommendedSupplierCode=SUP0002", "CAP-1", "99.05");
        verify(promptLoader).get(AiScene.SOURCING_RECOMMEND);
        verify(mdmService).priceStats("CAP-1", 12);
        verify(mdmService).supplierScore("SUP0002");
    }

    @Test
    @DisplayName("模型返回不一致 supplierCode：两次都丢弃，记录 detail 并退回规则结论")
    void discardsMismatchedModelSupplierCode() {
        stubComparison(view(
                item("CAP-1", "贴片电容", "100", "0.0810",
                        quote("SUP0002", "供应商2", "0.0810", 10, "99.05", "0.9500", "0.9800", true))));
        when(modelKey.configured()).thenReturn(true);
        when(responseSpec.entity(SourcingRecommendService.RecommendModel.class))
                .thenReturn(new SourcingRecommendService.RecommendModel("SUP0001", "模型理由", "模型风险"),
                        new SourcingRecommendService.RecommendModel("SUP0001", "模型理由2", "模型风险2"));

        ComparisonView.AiRecommendation result = service.recommend(201L);

        assertThat(result.supplierCode()).isEqualTo("SUP0002");
        assertThat(result.reason()).contains("加权分 99.05");
        assertThat(result.risk()).isEqualTo("无");
        assertThat(logRow.getDetail()).contains("DISCARDED_SUPPLIER_MISMATCH", "SUP0002", "SUP0001");
        assertThat(logRow.getIsSuccess()).isTrue();
        verify(meter).save(logRow);
        verify(meter, never()).recordFailure(any(), anyString(), anyLong());
        verify(chatClient, times(2)).prompt();
    }

    @Test
    @DisplayName("模型首次不一致、重试后一致：采用重试结果，不留丢弃记录")
    void usesModelConclusionAfterRetryMismatch() {
        stubComparison(view(
                item("CAP-1", "贴片电容", "100", "0.0810",
                        quote("SUP0002", "供应商2", "0.0810", 10, "99.05", "0.9500", "0.9800", true))));
        when(modelKey.configured()).thenReturn(true);
        when(responseSpec.entity(SourcingRecommendService.RecommendModel.class))
                .thenReturn(new SourcingRecommendService.RecommendModel("SUP0001", "错误理由", "错误风险"),
                        new SourcingRecommendService.RecommendModel("SUP0002", "正确理由", "正确风险"));

        ComparisonView.AiRecommendation result = service.recommend(201L);

        assertThat(result.supplierCode()).isEqualTo("SUP0002");
        assertThat(result.reason()).isEqualTo("正确理由");
        assertThat(result.risk()).isEqualTo("正确风险");
        assertThat(logRow.getDetail()).isNull();
        verify(meter).save(logRow);
        verify(chatClient, times(2)).prompt();
    }

    @Test
    @DisplayName("模型两次调用异常：降级为规则结论，记录 90003 失败日志")
    void fallsBackWhenModelThrowsTwice() {
        stubComparison(view(
                item("CAP-1", "贴片电容", "100", "0.0810",
                        quote("SUP0002", "供应商2", "0.0810", 10, "99.05", "0.9500", "0.9800", true))));
        when(modelKey.configured()).thenReturn(true);
        when(responseSpec.entity(SourcingRecommendService.RecommendModel.class))
                .thenThrow(new RuntimeException("timeout"))
                .thenThrow(new RuntimeException("still timeout"));

        ComparisonView.AiRecommendation result = service.recommend(201L);

        assertThat(result.supplierCode()).isEqualTo("SUP0002");
        assertThat(result.reason()).contains("加权分 99.05");
        verify(meter).recordFailure(any(AiCallLog.class), eq(ErrorCode.AI_PARSE_FAILED.code()), anyLong());
        verify(meter, never()).save(any());
        verify(chatClient, times(2)).prompt();
    }

    @Test
    @DisplayName("模型两次返回空字段：降级为规则结论，记录 90003 失败日志")
    void fallsBackWhenModelOutputIncomplete() {
        stubComparison(view(
                item("CAP-1", "贴片电容", "100", "0.0810",
                        quote("SUP0002", "供应商2", "0.0810", 10, "99.05", "0.9500", "0.9800", true))));
        when(modelKey.configured()).thenReturn(true);
        when(responseSpec.entity(SourcingRecommendService.RecommendModel.class))
                .thenReturn(new SourcingRecommendService.RecommendModel("SUP0002", " ", "风险"),
                        new SourcingRecommendService.RecommendModel("SUP0002", "理由", null));

        ComparisonView.AiRecommendation result = service.recommend(201L);

        assertThat(result.supplierCode()).isEqualTo("SUP0002");
        assertThat(result.reason()).contains("加权分 99.05");
        verify(meter).recordFailure(any(AiCallLog.class), eq(ErrorCode.AI_PARSE_FAILED.code()), anyLong());
        verify(meter, never()).save(any());
        verify(chatClient, times(2)).prompt();
    }

    // ---------------------------------------------------------------- 测试夹具

    private void stubComparison(ComparisonView view) {
        when(sourcingService.comparison(view.rfqId())).thenReturn(view);
    }

    private static ComparisonView view(ComparisonView.ItemComparison... items) {
        return new ComparisonView(201L, List.of(items), null);
    }

    private static ComparisonView.ItemComparison item(String itemCode, String itemName, String qty,
                                                       String bestPrice,
                                                       ComparisonView.QuoteComparison... quotes) {
        return new ComparisonView.ItemComparison(itemCode, itemName,
                new BigDecimal(qty), new BigDecimal(bestPrice), List.of(quotes));
    }

    private static ComparisonView.QuoteComparison quote(String supplierCode, String supplierName,
                                                        String unitPrice, Integer leadTimeDays, String score,
                                                        String onTimeRate, String qualityRate,
                                                        boolean recommended) {
        return new ComparisonView.QuoteComparison(supplierCode, supplierName, new BigDecimal(unitPrice),
                leadTimeDays, LocalDate.of(2099, 1, 1), score, onTimeRate, qualityRate, recommended);
    }
}
