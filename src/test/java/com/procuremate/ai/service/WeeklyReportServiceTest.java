package com.procuremate.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.procuremate.ai.AiScene;
import com.procuremate.ai.api.dto.WeeklyReportView;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.config.ModelKey;
import com.procuremate.ai.config.PromptLoader;
import com.procuremate.ai.config.TokenMeterAdvisor;
import com.procuremate.ai.domain.AiCallLog;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.po.infra.PoOrderRepository;
import com.procuremate.pr.infra.PrRequisitionRepository;
import com.procuremate.settlement.domain.MatchResult;
import com.procuremate.settlement.infra.StMatchResultRepository;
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
import java.time.LocalDateTime;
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
 * B15d 采购周报编排单测（T5.4 / docs/03 3.11 / docs/08 T5.4）。
 *
 * <p>核心断言：
 * <ol>
 *   <li>统计数字由系统直查数据库算好，{@code stats} 永取系统结果；</li>
 *   <li>模型只负责组织 Markdown，未配 Key 不调模型也不写日志；</li>
 *   <li>模型两次失败或输出为空时降级为规则模板，并记录 90003 失败日志；</li>
 *   <li>输出空/代码围栏的清洗与重试。</li>
 * </ol>
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class WeeklyReportServiceTest {

    @Mock
    private PrRequisitionRepository requisitionRepository;
    @Mock
    private PoOrderRepository poOrderRepository;
    @Mock
    private StMatchResultRepository matchResultRepository;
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
    private WeeklyReportService service;
    private AiCallLog logRow;

    @BeforeEach
    void setUp() {
        service = new WeeklyReportService(requisitionRepository, poOrderRepository, matchResultRepository,
                promptLoader, chatClient, meter, gate, properties, modelKey, objectMapper);
        logRow = new AiCallLog();
        AiGate.Lease lease = mock(AiGate.Lease.class);
        lenient().when(gate.enter(any(), any(), anyString())).thenReturn(lease);
        lenient().when(meter.newLog(any(), anyString(), anyString())).thenReturn(logRow);
        lenient().when(promptLoader.get(AiScene.WEEKLY_REPORT)).thenReturn("system");
        lenient().when(properties.getModelName()).thenReturn("deepseek-chat");
        lenient().when(modelKey.configured()).thenReturn(false);
        lenient().when(chatClient.prompt()).thenReturn(requestSpec);
        lenient().when(requestSpec.system(anyString())).thenReturn(requestSpec);
        lenient().when(requestSpec.user(anyString())).thenReturn(requestSpec);
        lenient().when(requestSpec.advisors(any(Consumer.class))).thenReturn(requestSpec);
        lenient().when(requestSpec.call()).thenReturn(responseSpec);
    }

    // ---------------------------------------------------------------- 参数校验

    @Test
    @DisplayName("from 为空：10001，且不进闸门")
    void rejectsNullFrom() {
        assertThatThrownBy(() -> service.report(null, LocalDate.of(2026, 12, 7)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        verify(gate, never()).enter(any(), any(), anyString());
    }

    @Test
    @DisplayName("to 为空：10001")
    void rejectsNullTo() {
        assertThatThrownBy(() -> service.report(LocalDate.of(2026, 12, 1), null))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        verify(gate, never()).enter(any(), any(), anyString());
    }

    @Test
    @DisplayName("to 早于 from：10001，且不进闸门")
    void rejectsToBeforeFrom() {
        assertThatThrownBy(() -> service.report(LocalDate.of(2026, 12, 8), LocalDate.of(2026, 12, 1)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        verify(gate, never()).enter(any(), any(), anyString());
    }

    // ---------------------------------------------------------------- 规则统计与降级

    @Test
    @DisplayName("未配置 Key：返回规则模板，stats 取系统统计，不调用模型")
    void returnsTemplateWhenModelNotConfigured() {
        stubStats(12, new BigDecimal("125000.00"), 3);

        WeeklyReportView view = service.report(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7));

        assertThat(view.stats().prCount()).isEqualTo(12);
        assertThat(view.stats().poAmount()).isEqualTo("125000.00");
        assertThat(view.stats().anomalyCount()).isEqualTo(3);
        assertThat(view.markdown()).contains("## 本周采购概览（2026-12-01 至 2026-12-07）",
                "- 新增采购申请：12 单",
                "- 采购订单金额：125000.00 元（不含草稿与已取消订单）",
                "- 三单匹配差异记录：3 条",
                "三单匹配差异记录 3 条，建议逐单复核。");
        verify(chatClient, never()).prompt();
        verify(meter, never()).newLog(any(), anyString(), anyString());
        verify(gate).enter(any(), eq(AiScene.WEEKLY_REPORT), contains("from=2026-12-01"));
    }

    @Test
    @DisplayName("统计为零且无差异：金额按 0.00 输出，模板不出现负数或 null")
    void templateHandlesZeroStats() {
        stubStats(0, null, 0);

        WeeklyReportView view = service.report(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7));

        assertThat(view.stats().prCount()).isZero();
        assertThat(view.stats().poAmount()).isEqualTo("0.00");
        assertThat(view.stats().anomalyCount()).isZero();
        assertThat(view.markdown()).contains("- 新增采购申请：0 单", "- 采购订单金额：0.00 元",
                "## 异常与风险\n- 本周无相关数据");
    }

    @Test
    @DisplayName("金额四舍五入到 2 位小数（HALF_UP）并按字符串返回")
    void roundsPoAmountToTwoDecimals() {
        stubStats(1, new BigDecimal("12.345"), 0);

        WeeklyReportView view = service.report(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7));

        assertThat(view.stats().poAmount()).isEqualTo("12.35");
        assertThat(view.markdown()).contains("采购订单金额：12.35 元");
    }

    @Test
    @DisplayName("统计区间含首尾：from 00:00 起、to 次日 00:00 止")
    void queriesInclusiveDateRange() {
        when(requisitionRepository.countByCreatedAtGreaterThanEqualAndCreatedAtLessThan(
                any(LocalDateTime.class), any(LocalDateTime.class))).thenReturn(2L);
        when(poOrderRepository.sumEffectiveAmount(any(LocalDateTime.class), any(LocalDateTime.class)))
                .thenReturn(new BigDecimal("10.00"));
        when(matchResultRepository.countDiffs(eq(MatchResult.MATCHED),
                any(LocalDateTime.class), any(LocalDateTime.class))).thenReturn(1L);

        service.report(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7));

        verify(requisitionRepository).countByCreatedAtGreaterThanEqualAndCreatedAtLessThan(
                LocalDate.of(2026, 12, 1).atStartOfDay(), LocalDate.of(2026, 12, 8).atStartOfDay());
        verify(poOrderRepository).sumEffectiveAmount(
                LocalDate.of(2026, 12, 1).atStartOfDay(), LocalDate.of(2026, 12, 8).atStartOfDay());
        verify(matchResultRepository).countDiffs(eq(MatchResult.MATCHED),
                eq(LocalDate.of(2026, 12, 1).atStartOfDay()), eq(LocalDate.of(2026, 12, 8).atStartOfDay()));
    }

    // ---------------------------------------------------------------- 模型路径

    @Test
    @DisplayName("模型成功：采用模型 Markdown，stats 仍取系统结果，记录成功日志")
    void usesModelMarkdownOnSuccess() {
        stubStats(12, new BigDecimal("125000.00"), 3);
        when(modelKey.configured()).thenReturn(true);
        when(responseSpec.content()).thenReturn("## 本周采购概览\n- 新增采购申请 12 单\n- 采购订单金额 125000.00 元");

        WeeklyReportView view = service.report(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7));

        assertThat(view.markdown()).startsWith("## 本周采购概览").contains("12 单", "125000.00 元");
        assertThat(view.stats().prCount()).isEqualTo(12);
        assertThat(view.stats().poAmount()).isEqualTo("125000.00");
        assertThat(view.stats().anomalyCount()).isEqualTo(3);
        assertThat(logRow.getIsSuccess()).isTrue();
        assertThat(logRow.getLatencyMs()).isNotNull();
        verify(meter).save(logRow);
        verify(meter, never()).recordFailure(any(), anyString(), anyLong());
        verify(promptLoader).get(AiScene.WEEKLY_REPORT);
        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).user(userCaptor.capture());
        assertThat(userCaptor.getValue())
                .contains("\"from\":\"2026-12-01\"", "\"to\":\"2026-12-07\"",
                        "\"prCount\":12", "\"poAmount\":\"125000.00\"", "\"anomalyCount\":3");
    }

    @Test
    @DisplayName("模型输出被 ```markdown 围栏包裹：剥离围栏返回正文")
    void stripsCodeFence() {
        stubStats(1, new BigDecimal("1.00"), 0);
        when(modelKey.configured()).thenReturn(true);
        when(responseSpec.content())
                .thenReturn("```markdown\n## 本周采购概览\n- 新增采购申请 1 单\n```");

        WeeklyReportView view = service.report(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7));

        assertThat(view.markdown()).isEqualTo("## 本周采购概览\n- 新增采购申请 1 单");
        verify(chatClient, times(1)).prompt();
    }

    @Test
    @DisplayName("模型首次返回空、重试后成功：采用重试结果")
    void retriesWhenModelReturnsBlank() {
        stubStats(1, new BigDecimal("1.00"), 0);
        when(modelKey.configured()).thenReturn(true);
        when(responseSpec.content()).thenReturn("   ", "## 本周采购概览\n- 新增采购申请 1 单");

        WeeklyReportView view = service.report(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7));

        assertThat(view.markdown()).startsWith("## 本周采购概览");
        verify(chatClient, times(2)).prompt();
        verify(meter).save(logRow);
        verify(meter, never()).recordFailure(any(), anyString(), anyLong());
    }

    @Test
    @DisplayName("模型两次返回空：降级为规则模板并记录 90003")
    void fallsBackWhenModelReturnsBlankTwice() {
        stubStats(2, new BigDecimal("5.00"), 1);
        when(modelKey.configured()).thenReturn(true);
        when(responseSpec.content()).thenReturn("  ", null);

        WeeklyReportView view = service.report(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7));

        assertThat(view.markdown()).contains("## 本周采购概览（2026-12-01 至 2026-12-07）", "- 新增采购申请：2 单");
        assertThat(view.stats().prCount()).isEqualTo(2);
        verify(chatClient, times(2)).prompt();
        verify(meter).recordFailure(any(AiCallLog.class), eq(ErrorCode.AI_PARSE_FAILED.code()), anyLong());
        verify(meter, never()).save(any());
    }

    @Test
    @DisplayName("模型两次调用异常：降级为规则模板并记录 90003")
    void fallsBackWhenModelThrowsTwice() {
        stubStats(3, new BigDecimal("9.90"), 0);
        when(modelKey.configured()).thenReturn(true);
        when(responseSpec.content())
                .thenThrow(new RuntimeException("timeout"))
                .thenThrow(new RuntimeException("still timeout"));

        WeeklyReportView view = service.report(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7));

        assertThat(view.markdown()).contains("- 新增采购申请：3 单", "- 采购订单金额：9.90 元");
        assertThat(view.stats().anomalyCount()).isZero();
        verify(chatClient, times(2)).prompt();
        verify(meter).recordFailure(any(AiCallLog.class), eq(ErrorCode.AI_PARSE_FAILED.code()), anyLong());
        verify(meter, never()).save(any());
    }

    // ---------------------------------------------------------------- 测试夹具

    private void stubStats(long prCount, BigDecimal amount, long anomalyCount) {
        when(requisitionRepository.countByCreatedAtGreaterThanEqualAndCreatedAtLessThan(
                any(LocalDateTime.class), any(LocalDateTime.class))).thenReturn(prCount);
        when(poOrderRepository.sumEffectiveAmount(any(LocalDateTime.class), any(LocalDateTime.class)))
                .thenReturn(amount);
        when(matchResultRepository.countDiffs(eq(MatchResult.MATCHED),
                any(LocalDateTime.class), any(LocalDateTime.class))).thenReturn(anomalyCount);
    }
}
