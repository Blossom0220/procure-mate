package com.procuremate.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.procuremate.ai.AiScene;
import com.procuremate.ai.api.dto.AnomalyExplainView;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.config.ModelKey;
import com.procuremate.ai.config.PromptLoader;
import com.procuremate.ai.config.TokenMeterAdvisor;
import com.procuremate.ai.domain.AiCallLog;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.inbound.domain.IbReceipt;
import com.procuremate.inbound.domain.IbReceiptLine;
import com.procuremate.inbound.domain.ReceiptStatus;
import com.procuremate.inbound.infra.IbReceiptLineRepository;
import com.procuremate.inbound.infra.IbReceiptRepository;
import com.procuremate.mdm.api.dto.PriceStats;
import com.procuremate.mdm.api.dto.SupplierView;
import com.procuremate.mdm.service.MdmService;
import com.procuremate.po.domain.PoLine;
import com.procuremate.po.domain.PoOrder;
import com.procuremate.po.domain.PoStatus;
import com.procuremate.po.infra.PoLineRepository;
import com.procuremate.po.infra.PoOrderRepository;
import com.procuremate.settlement.api.dto.MatchDiffView;
import com.procuremate.settlement.domain.InvoiceStatus;
import com.procuremate.settlement.domain.MatchResult;
import com.procuremate.settlement.domain.StInvoice;
import com.procuremate.settlement.domain.StMatchResult;
import com.procuremate.settlement.infra.StInvoiceRepository;
import com.procuremate.settlement.infra.StMatchResultRepository;
import com.procuremate.sourcing.domain.ScQuote;
import com.procuremate.sourcing.domain.ScQuoteLine;
import com.procuremate.sourcing.infra.ScQuoteLineRepository;
import com.procuremate.sourcing.infra.ScQuoteRepository;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
 * B15c 异常解释编排单测（T5.3 / docs/04 S-5）。
 *
 * <p>核心断言：
 * <ol>
 *   <li>非异常不调用模型、不写调用日志；</li>
 *   <li>三类异常 facts 数字完全由规则算出；</li>
 *   <li>未配置 Key 或模型两次失败时降级为规则模板，facts 不被模型改写；</li>
 *   <li>非法 type / refId 直接 10001，不进闸门。</li>
 * </ol>
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class AnomalyExplainServiceTest {

    @Mock
    private PoOrderRepository poOrderRepository;
    @Mock
    private PoLineRepository poLineRepository;
    @Mock
    private IbReceiptRepository receiptRepository;
    @Mock
    private IbReceiptLineRepository receiptLineRepository;
    @Mock
    private ScQuoteRepository quoteRepository;
    @Mock
    private ScQuoteLineRepository quoteLineRepository;
    @Mock
    private StInvoiceRepository invoiceRepository;
    @Mock
    private StMatchResultRepository matchResultRepository;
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
    private AnomalyExplainService service;
    private AiCallLog logRow;

    @BeforeEach
    void setUp() {
        service = new AnomalyExplainService(poOrderRepository, poLineRepository, receiptRepository,
                receiptLineRepository, quoteRepository, quoteLineRepository, invoiceRepository,
                matchResultRepository, mdmService, promptLoader, chatClient, meter, gate, properties,
                modelKey, objectMapper);
        logRow = new AiCallLog();
        AiGate.Lease lease = mock(AiGate.Lease.class);
        lenient().when(gate.enter(any(), any(), anyString())).thenReturn(lease);
        lenient().when(meter.newLog(any(), anyString(), anyString())).thenReturn(logRow);
        lenient().when(promptLoader.get(AiScene.ANOMALY_EXPLAIN)).thenReturn("system");
        lenient().when(properties.getModelName()).thenReturn("deepseek-chat");
        lenient().when(modelKey.configured()).thenReturn(false);
        lenient().when(chatClient.prompt()).thenReturn(requestSpec);
        lenient().when(requestSpec.system(anyString())).thenReturn(requestSpec);
        lenient().when(requestSpec.user(anyString())).thenReturn(requestSpec);
        lenient().when(requestSpec.advisors(any(Consumer.class))).thenReturn(requestSpec);
        lenient().when(requestSpec.call()).thenReturn(responseSpec);
    }

    // ---------------------------------------------------------------- 参数校验与闸门

    @Test
    @DisplayName("非法 type：直接 10001，不进闸门")
    void rejectsInvalidType() {
        assertThatThrownBy(() -> service.explain("BOGUS", 1L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        verify(gate, never()).enter(any(), any(), anyString());
    }

    @Test
    @DisplayName("refId 非正：直接 10001，不进闸门")
    void rejectsInvalidRefId() {
        assertThatThrownBy(() -> service.explain("DELAY", 0L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        verify(gate, never()).enter(any(), any(), anyString());
    }

    @Test
    @DisplayName("采购订单不存在：10004")
    void poNotFound() {
        when(poOrderRepository.findById(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.explain("DELAY", 999L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
        verify(chatClient, never()).prompt();
    }

    // ---------------------------------------------------------------- DELAY

    @Test
    @DisplayName("DELAY 未超阈值：返回无异常，不调用模型")
    void delayWithinThresholdIsNotAnomaly() {
        LocalDate today = LocalDate.now();
        when(poOrderRepository.findById(1L)).thenReturn(Optional.of(
                order(1L, "PO2026120001", "SUP0001", today.minusDays(10))));
        when(poLineRepository.findByPoIdOrderByLineNoAsc(1L)).thenReturn(List.of(
                poLine(11L, 1L, "CAP-1", "100", "100", today)));

        AnomalyExplainView result = service.explain("DELAY", 1L);

        assertThat(result.summary()).isEqualTo("无异常");
        assertThat(result.possibleCauses()).isEmpty();
        assertThat(result.suggestedActions()).isEmpty();
        assertThat(result.facts().get("delayDays")).isEqualTo(0L);
        assertThat(result.facts().get("affectedLines")).isEqualTo(0);
        verify(chatClient, never()).prompt();
        verify(modelKey, never()).configured();
        verify(gate).enter(any(), eq(AiScene.ANOMALY_EXPLAIN), contains("type=DELAY"));
    }

    @Test
    @DisplayName("DELAY 超阈值且未配 Key：返回规则模板，facts 含延误天数")
    void delayAnomalyFallsBackWithoutKey() {
        LocalDate today = LocalDate.now();
        when(poOrderRepository.findById(1L)).thenReturn(Optional.of(
                order(1L, "PO2026120001", "SUP0001", today.minusDays(20))));
        when(poLineRepository.findByPoIdOrderByLineNoAsc(1L)).thenReturn(List.of(
                poLine(11L, 1L, "CAP-1", "100", "0", today.minusDays(7))));

        AnomalyExplainView result = service.explain("DELAY", 1L);

        assertThat(result.summary()).contains("PO2026120001", "交期延误 7 天", "影响 1 行明细");
        assertThat(result.possibleCauses()).hasSize(2);
        assertThat(result.suggestedActions()).hasSize(2);
        assertThat(result.facts().get("delayDays")).isEqualTo(7L);
        assertThat(result.facts().get("affectedLines")).isEqualTo(1);
        assertThat(result.facts().get("thresholdDays")).isEqualTo(3);
        List<?> lines = (List<?>) result.facts().get("lines");
        assertThat(lines).hasSize(1);
        verify(chatClient, never()).prompt();
    }

    @Test
    @DisplayName("DELAY 已收满的行用收货日期计算延误，而不是今天")
    void delayUsesReceiptDateForFullyReceivedLine() {
        when(poOrderRepository.findById(1L)).thenReturn(Optional.of(
                order(1L, "PO2026120001", "SUP0001", LocalDate.of(2026, 11, 20))));
        when(poLineRepository.findByPoIdOrderByLineNoAsc(1L)).thenReturn(List.of(
                poLine(11L, 1L, "CAP-1", "100", "100", LocalDate.of(2026, 12, 1))));
        IbReceipt receipt = new IbReceipt();
        receipt.setId(9L);
        receipt.setPoId(1L);
        receipt.setStatus(ReceiptStatus.POSTED);
        receipt.setReceivedAt(LocalDateTime.of(2026, 12, 8, 10, 0));
        IbReceiptLine receiptLine = new IbReceiptLine();
        receiptLine.setReceiptId(9L);
        receiptLine.setPoLineId(11L);
        when(receiptRepository.findByPoIdAndStatus(1L, ReceiptStatus.POSTED)).thenReturn(List.of(receipt));
        when(receiptLineRepository.findByReceiptIdInOrderByReceiptIdAscLineNoAsc(List.of(9L)))
                .thenReturn(List.of(receiptLine));

        AnomalyExplainView result = service.explain("DELAY", 1L);

        assertThat(result.facts().get("delayDays")).isEqualTo(7L);
        assertThat(result.facts().get("affectedLines")).isEqualTo(1);
        List<?> lines = (List<?>) result.facts().get("lines");
        Map<?, ?> row = (Map<?, ?>) lines.get(0);
        assertThat(row.get("actualDate")).isEqualTo("2026-12-08");
        assertThat(row.get("delayDays")).isEqualTo(7L);
    }

    @Test
    @DisplayName("DELAY 没有约定交期时按订单日期 + 供应商交期推算期望交期")
    void delayFallsBackToSupplierLeadTime() {
        LocalDate orderDate = LocalDate.now();
        when(poOrderRepository.findById(1L)).thenReturn(Optional.of(
                order(1L, "PO2026120001", "SUP0001", orderDate)));
        when(poLineRepository.findByPoIdOrderByLineNoAsc(1L)).thenReturn(List.of(
                poLine(11L, 1L, "CAP-1", "100", "0", null)));
        when(mdmService.supplier("SUP0001")).thenReturn(
                new SupplierView(1L, "SUP0001", "供应商1", null, null, 30, 30, null, true, List.of()));

        AnomalyExplainView result = service.explain("DELAY", 1L);

        List<?> lines = (List<?>) result.facts().get("lines");
        Map<?, ?> row = (Map<?, ?>) lines.get(0);
        assertThat(row.get("expectDate")).isEqualTo(orderDate.plusDays(30).toString());
        verify(mdmService).supplier("SUP0001");
    }

    // ---------------------------------------------------------------- PRICE_DEVIATION

    @Test
    @DisplayName("PRICE_DEVIATION 偏离 25%：判定异常并按规则模板降级")
    void priceDeviationOverThreshold() {
        when(quoteRepository.findById(21L)).thenReturn(Optional.of(quote(21L, "SUP0001")));
        when(quoteLineRepository.findByQuoteIdOrderByItemCodeAsc(21L)).thenReturn(List.of(
                quoteLine("CAP-1", "0.1000")));
        when(mdmService.priceStats("CAP-1", 12)).thenReturn(
                new PriceStats("CAP-1", 12, new BigDecimal("0.0800"), new BigDecimal("0.0700"),
                        new BigDecimal("0.0900"), new BigDecimal("0.0850"), LocalDate.of(2026, 11, 1), 5));

        AnomalyExplainView result = service.explain("PRICE_DEVIATION", 21L);

        assertThat(result.summary()).contains("SUP0001", "1 行报价偏离", "超过 15%", "25.00%");
        assertThat(result.facts().get("deviationPct")).isEqualTo("25.00");
        assertThat(result.facts().get("affectedLines")).isEqualTo(1);
        assertThat(result.facts().get("thresholdPct")).isEqualTo(15);
        List<?> lines = (List<?>) result.facts().get("lines");
        Map<?, ?> row = (Map<?, ?>) lines.get(0);
        assertThat(row.get("deviationPct")).isEqualTo("25.00");
        assertThat(row.get("exceeded")).isEqualTo(true);
        verify(chatClient, never()).prompt();
    }

    @Test
    @DisplayName("PRICE_DEVIATION 偏离 12.5% 未超阈值：无异常，不调用模型")
    void priceDeviationWithinThresholdIsNotAnomaly() {
        when(quoteRepository.findById(21L)).thenReturn(Optional.of(quote(21L, "SUP0001")));
        when(quoteLineRepository.findByQuoteIdOrderByItemCodeAsc(21L)).thenReturn(List.of(
                quoteLine("CAP-1", "0.0900")));
        when(mdmService.priceStats("CAP-1", 12)).thenReturn(
                new PriceStats("CAP-1", 12, new BigDecimal("0.0800"), new BigDecimal("0.0700"),
                        new BigDecimal("0.0900"), new BigDecimal("0.0850"), LocalDate.of(2026, 11, 1), 5));

        AnomalyExplainView result = service.explain("PRICE_DEVIATION", 21L);

        assertThat(result.summary()).isEqualTo("无异常");
        assertThat(result.facts().get("deviationPct")).isEqualTo("0.00");
        assertThat(result.facts().get("affectedLines")).isEqualTo(0);
        verify(chatClient, never()).prompt();
    }

    @Test
    @DisplayName("PRICE_DEVIATION 无历史成交记录：不判定为异常")
    void priceDeviationWithoutHistoryIsNotAnomaly() {
        when(quoteRepository.findById(21L)).thenReturn(Optional.of(quote(21L, "SUP0001")));
        when(quoteLineRepository.findByQuoteIdOrderByItemCodeAsc(21L)).thenReturn(List.of(
                quoteLine("CAP-1", "99.0000")));
        when(mdmService.priceStats("CAP-1", 12)).thenReturn(
                new PriceStats("CAP-1", 12, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                        BigDecimal.ZERO, null, 0));

        AnomalyExplainView result = service.explain("PRICE_DEVIATION", 21L);

        assertThat(result.summary()).isEqualTo("无异常");
        assertThat(result.facts().get("affectedLines")).isEqualTo(0);
        verify(chatClient, never()).prompt();
    }

    @Test
    @DisplayName("报价单不存在：10004")
    void quoteNotFound() {
        when(quoteRepository.findById(404L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.explain("PRICE_DEVIATION", 404L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
    }

    // ---------------------------------------------------------------- MATCH_DIFF

    @Test
    @DisplayName("MATCH_DIFF 非 MATCHED：facts 给出差异行数与金额差")
    void matchDiffNotMatched() throws Exception {
        StInvoice invoice = invoice(51L, "INV-001");
        StMatchResult latest = matchResult(61L, 51L, 7L, MatchResult.QTY_DIFF,
                List.of(new MatchDiffView("CAP-1", "贴片电容", new BigDecimal("100"),
                        new BigDecimal("100"), new BigDecimal("200"), new BigDecimal("100"),
                        new BigDecimal("0.0810"))));
        StMatchResult previous = matchResult(60L, 51L, 7L, MatchResult.AMOUNT_DIFF, List.of());
        when(invoiceRepository.findById(51L)).thenReturn(Optional.of(invoice));
        when(matchResultRepository.findByInvoiceIdOrderByIdDesc(51L))
                .thenReturn(List.of(latest, previous));
        when(poOrderRepository.findById(7L)).thenReturn(Optional.of(
                order(7L, "PO2026120007", "SUP0001", LocalDate.of(2026, 12, 1))));

        AnomalyExplainView result = service.explain("MATCH_DIFF", 51L);

        assertThat(result.summary()).contains("INV-001", "QTY_DIFF", "1 行差异");
        assertThat(result.facts().get("result")).isEqualTo("QTY_DIFF");
        assertThat(result.facts().get("poNo")).isEqualTo("PO2026120007");
        assertThat(result.facts().get("affectedLines")).isEqualTo(1);
        assertThat(result.facts().get("amountGap")).isEqualTo("8.1000");
        List<?> history = (List<?>) result.facts().get("lines");
        assertThat(history).hasSize(1);
        verify(chatClient, never()).prompt();
    }

    @Test
    @DisplayName("MATCH_DIFF 已 MATCHED：返回无异常，不调用模型")
    void matchDiffMatchedIsNotAnomaly() throws Exception {
        when(invoiceRepository.findById(51L)).thenReturn(Optional.of(invoice(51L, "INV-001")));
        when(matchResultRepository.findByInvoiceIdOrderByIdDesc(51L))
                .thenReturn(List.of(matchResult(61L, 51L, 7L, MatchResult.MATCHED, List.of())));
        when(poOrderRepository.findById(7L)).thenReturn(Optional.empty());

        AnomalyExplainView result = service.explain("MATCH_DIFF", 51L);

        assertThat(result.summary()).isEqualTo("无异常");
        assertThat(result.facts().get("result")).isEqualTo("MATCHED");
        assertThat(result.facts().get("affectedLines")).isEqualTo(0);
        verify(chatClient, never()).prompt();
    }

    @Test
    @DisplayName("发票不存在：10004")
    void invoiceNotFound() {
        when(invoiceRepository.findById(404L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.explain("MATCH_DIFF", 404L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
    }

    @Test
    @DisplayName("发票尚无匹配记录：10004")
    void matchResultNotFound() {
        when(invoiceRepository.findById(51L)).thenReturn(Optional.of(invoice(51L, "INV-001")));
        when(matchResultRepository.findByInvoiceIdOrderByIdDesc(51L)).thenReturn(List.of());

        assertThatThrownBy(() -> service.explain("MATCH_DIFF", 51L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
        verify(chatClient, never()).prompt();
    }

    // ---------------------------------------------------------------- 模型路径与降级

    @Test
    @DisplayName("模型成功：采用模型解释，facts 仍为规则结果，记录成功日志")
    void delayModelSuccessKeepsRuleFacts() {
        LocalDate today = LocalDate.now();
        when(poOrderRepository.findById(1L)).thenReturn(Optional.of(
                order(1L, "PO2026120001", "SUP0001", today.minusDays(20))));
        when(poLineRepository.findByPoIdOrderByLineNoAsc(1L)).thenReturn(List.of(
                poLine(11L, 1L, "CAP-1", "100", "0", today.minusDays(7))));
        when(modelKey.configured()).thenReturn(true);
        when(responseSpec.entity(AnomalyExplainService.AnomalyModel.class))
                .thenReturn(new AnomalyExplainService.AnomalyModel("模型结论", List.of("原因一", "原因二", "原因三", "原因四"),
                        List.of("联系供应商")));

        AnomalyExplainView result = service.explain("DELAY", 1L);

        assertThat(result.summary()).isEqualTo("模型结论");
        assertThat(result.possibleCauses()).hasSize(3);
        assertThat(result.suggestedActions()).containsExactly("联系供应商");
        assertThat(result.facts().get("delayDays")).isEqualTo(7L);
        assertThat(logRow.getIsSuccess()).isTrue();
        assertThat(logRow.getLatencyMs()).isNotNull();
        verify(meter).save(logRow);
        verify(meter, never()).recordFailure(any(), anyString(), anyLong());
        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).user(userCaptor.capture());
        assertThat(userCaptor.getValue()).contains("\"anomalyType\":\"DELAY\"", "\"delayDays\":7");
        verify(promptLoader).get(AiScene.ANOMALY_EXPLAIN);
    }

    @Test
    @DisplayName("模型两次失败：降级规则模板并记录 90003 失败日志")
    void modelFailureTwiceFallsBack() {
        LocalDate today = LocalDate.now();
        when(poOrderRepository.findById(1L)).thenReturn(Optional.of(
                order(1L, "PO2026120001", "SUP0001", today.minusDays(20))));
        when(poLineRepository.findByPoIdOrderByLineNoAsc(1L)).thenReturn(List.of(
                poLine(11L, 1L, "CAP-1", "100", "0", today.minusDays(7))));
        when(modelKey.configured()).thenReturn(true);
        when(responseSpec.entity(AnomalyExplainService.AnomalyModel.class))
                .thenThrow(new RuntimeException("timeout"))
                .thenThrow(new RuntimeException("still timeout"));

        AnomalyExplainView result = service.explain("DELAY", 1L);

        assertThat(result.summary()).contains("PO2026120001", "交期延误 7 天");
        assertThat(result.facts().get("delayDays")).isEqualTo(7L);
        verify(meter).recordFailure(eq(logRow), eq(ErrorCode.AI_PARSE_FAILED.code()), anyLong());
        verify(meter, never()).save(any());
        verify(chatClient, times(2)).prompt();
    }

    @Test
    @DisplayName("模型首次缺字段、重试成功：采用第二次结果")
    void modelIncompleteThenRetrySucceeds() {
        LocalDate today = LocalDate.now();
        when(poOrderRepository.findById(1L)).thenReturn(Optional.of(
                order(1L, "PO2026120001", "SUP0001", today.minusDays(20))));
        when(poLineRepository.findByPoIdOrderByLineNoAsc(1L)).thenReturn(List.of(
                poLine(11L, 1L, "CAP-1", "100", "0", today.minusDays(7))));
        when(modelKey.configured()).thenReturn(true);
        when(responseSpec.entity(AnomalyExplainService.AnomalyModel.class))
                .thenReturn(new AnomalyExplainService.AnomalyModel("", List.of(), List.of()),
                        new AnomalyExplainService.AnomalyModel("重试后结论", List.of("原因"), List.of("动作")));

        AnomalyExplainView result = service.explain("DELAY", 1L);

        assertThat(result.summary()).isEqualTo("重试后结论");
        assertThat(result.possibleCauses()).containsExactly("原因");
        assertThat(result.suggestedActions()).containsExactly("动作");
        verify(meter).save(logRow);
        verify(chatClient, times(2)).prompt();
    }

    // ---------------------------------------------------------------- 测试夹具

    private static PoOrder order(Long id, String no, String supplierCode, LocalDate orderDate) {
        PoOrder order = new PoOrder();
        order.setId(id);
        order.setNo(no);
        order.setSupplierCode(supplierCode);
        order.setOrderDate(orderDate);
        order.setStatus(PoStatus.APPROVED);
        order.setTotalAmount(BigDecimal.ZERO);
        return order;
    }

    private static PoLine poLine(Long id, Long poId, String itemCode, String qty, String receivedQty,
                                 LocalDate expectDate) {
        PoLine line = new PoLine();
        line.setId(id);
        line.setPoId(poId);
        line.setItemCode(itemCode);
        line.setQty(new BigDecimal(qty));
        line.setReceivedQty(new BigDecimal(receivedQty));
        line.setExpectDate(expectDate);
        return line;
    }

    private static ScQuote quote(Long id, String supplierCode) {
        ScQuote quote = new ScQuote();
        quote.setId(id);
        quote.setRfqId(201L);
        quote.setSupplierCode(supplierCode);
        return quote;
    }

    private static ScQuoteLine quoteLine(String itemCode, String unitPrice) {
        ScQuoteLine line = new ScQuoteLine();
        line.setItemCode(itemCode);
        line.setUnitPrice(new BigDecimal(unitPrice));
        return line;
    }

    private static StInvoice invoice(Long id, String invoiceNo) {
        StInvoice invoice = new StInvoice();
        invoice.setId(id);
        invoice.setNo("INV2026120001");
        invoice.setInvoiceNo(invoiceNo);
        invoice.setSupplierCode("SUP0001");
        invoice.setPoId(7L);
        invoice.setAmount(BigDecimal.TEN);
        invoice.setTaxAmount(BigDecimal.ZERO);
        invoice.setInvoiceDate(LocalDate.of(2026, 12, 1));
        invoice.setStatus(InvoiceStatus.REGISTERED);
        return invoice;
    }

    private StMatchResult matchResult(Long id, Long invoiceId, Long poId, MatchResult result,
                                      List<MatchDiffView> diffs) throws Exception {
        StMatchResult row = new StMatchResult();
        row.setId(id);
        row.setInvoiceId(invoiceId);
        row.setPoId(poId);
        row.setResult(result);
        row.setDiffDetail(diffs == null || diffs.isEmpty() ? "[]" : objectMapper.writeValueAsString(diffs));
        row.setCreatedAt(LocalDateTime.of(2026, 12, 2, 9, 0));
        return row;
    }
}
