package com.procuremate.sourcing.service;

import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.mdm.api.dto.SupplierScore;
import com.procuremate.mdm.api.dto.SupplierView;
import com.procuremate.mdm.service.MdmService;
import com.procuremate.platform.seq.BizSeqGenerator;
import com.procuremate.pr.domain.PrLine;
import com.procuremate.pr.domain.PrRequisition;
import com.procuremate.pr.domain.PrStatus;
import com.procuremate.pr.infra.PrLineRepository;
import com.procuremate.pr.infra.PrRequisitionRepository;
import com.procuremate.pr.service.PrService;
import com.procuremate.sourcing.api.dto.AwardRequest;
import com.procuremate.sourcing.api.dto.QuoteRequest;
import com.procuremate.sourcing.api.dto.RfqCreateRequest;
import com.procuremate.sourcing.api.dto.RfqListItem;
import com.procuremate.sourcing.api.dto.RfqView;
import com.procuremate.sourcing.domain.RfqStatus;
import com.procuremate.sourcing.domain.ScQuote;
import com.procuremate.sourcing.domain.ScQuoteLine;
import com.procuremate.sourcing.domain.ScRfq;
import com.procuremate.sourcing.domain.ScRfqLine;
import com.procuremate.sourcing.infra.RfqSupplierStore;
import com.procuremate.sourcing.infra.ScAwardRepository;
import com.procuremate.sourcing.infra.ScQuoteLineRepository;
import com.procuremate.sourcing.infra.ScQuoteRepository;
import com.procuremate.sourcing.infra.ScRfqLineRepository;
import com.procuremate.sourcing.infra.ScRfqRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 询价服务单测：建单前置条件、报价校验与金额口径、比价推荐、定标与关闭。
 *
 * <p>只覆盖服务层分支；SQL 与事务边界靠 {@code tools/verify-b4.ps1} 端到端验证。
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class SourcingServiceTest {

    @Mock
    private ScRfqRepository rfqRepository;
    @Mock
    private ScRfqLineRepository rfqLineRepository;
    @Mock
    private ScQuoteRepository quoteRepository;
    @Mock
    private ScQuoteLineRepository quoteLineRepository;
    @Mock
    private ScAwardRepository awardRepository;
    @Mock
    private RfqSupplierStore supplierStore;
    @Mock
    private PrService prService;
    @Mock
    private PrLineRepository prLineRepository;
    @Mock
    private PrRequisitionRepository requisitionRepository;
    @Mock
    private MdmService mdmService;
    @Mock
    private BizSeqGenerator seqGenerator;

    @InjectMocks
    private SourcingService sourcingService;

    private PrRequisition pr;
    private PrLine prLine;
    private ScRfq rfq;
    private final AtomicReference<ScRfq> stored = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        pr = new PrRequisition();
        pr.setId(1L);
        pr.setNo("PR2026120001");
        pr.setStatus(PrStatus.APPROVED);
        pr.setRequesterId(3L);
        pr.setDeptCode("D04");

        prLine = new PrLine();
        prLine.setId(100L);
        prLine.setPrId(1L);
        prLine.setLineNo(1);
        prLine.setItemId(11L);
        prLine.setItemCode("CAP-0402-10UF-25V");
        prLine.setItemName("贴片电容 10uF 25V");
        prLine.setQty(new BigDecimal("100.0000"));
        prLine.setUnit("PCS");

        rfq = new ScRfq();
        rfq.setId(7L);
        rfq.setNo("RFQ2026120001");
        rfq.setPrId(1L);
        rfq.setStatus(RfqStatus.QUOTING);
        stored.set(rfq);

        org.mockito.Mockito.lenient().when(prService.snapshot(1L)).thenReturn(new PrService.Snapshot(pr, List.of(prLine)));
        org.mockito.Mockito.lenient().when(prLineRepository.findByPrIdOrderByLineNoAsc(1L)).thenReturn(List.of(prLine));
        org.mockito.Mockito.lenient().when(rfqRepository.findById(7L)).thenAnswer(inv -> Optional.ofNullable(stored.get()));
        org.mockito.Mockito.lenient().when(supplierStore.codes(7L)).thenReturn(List.of("SUP0001"));
        org.mockito.Mockito.lenient().when(awardRepository.findByRfqIdOrderByItemIdAsc(any())).thenReturn(List.of());
        org.mockito.Mockito.lenient().when(quoteLineRepository.findByQuoteIdOrderByItemCodeAsc(any())).thenReturn(List.of());
        org.mockito.Mockito.lenient().when(rfqLineRepository.findByRfqIdOrderByLineNoAsc(7L)).thenReturn(List.of(rfqLine()));
    }

    // ------------------------------------------------------------------ 建单

    @Test
    @DisplayName("列表：分页返回汇总行，含 PR 单号、供应商与三类计数")
    void listReturnsSummaryRows() {
        when(rfqRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(rfq), PageRequest.of(0, 20), 1));
        when(requisitionRepository.findAllById(anyList())).thenReturn(List.of(pr));
        when(rfqLineRepository.findByRfqIdInOrderByRfqIdAscLineNoAsc(anyList())).thenReturn(List.of(rfqLine()));
        when(quoteRepository.findByRfqIdInOrderByRfqIdAscSupplierCodeAsc(anyList()))
                .thenReturn(List.of(quoteEntity(70L, "SUP0001", new BigDecimal("0.9000"))));
        when(awardRepository.findByRfqIdInOrderByRfqIdAscItemIdAsc(anyList())).thenReturn(List.of());
        when(supplierStore.codesFor(anyList())).thenReturn(Map.of(7L, List.of("SUP0001", "SUP0002")));

        PageResult<RfqListItem> result = sourcingService.list(null, null, null, PageQuery.of(1, 20));

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.items()).hasSize(1);
        RfqListItem item = result.items().get(0);
        assertThat(item.no()).isEqualTo("RFQ2026120001");
        assertThat(item.prNo()).isEqualTo("PR2026120001");
        assertThat(item.status()).isEqualTo(RfqStatus.QUOTING);
        assertThat(item.supplierCodes()).containsExactly("SUP0001", "SUP0002");
        assertThat(item.lineCount()).isEqualTo(1);
        assertThat(item.quoteCount()).isEqualTo(1);
        assertThat(item.awardCount()).isEqualTo(0);
    }

    @Test
    @DisplayName("列表：空页不触发批量查询")
    void listEmptyPageSkipsBatches() {
        when(rfqRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        PageResult<RfqListItem> result = sourcingService.list(1L, "CLOSED", "RFQ", PageQuery.of(1, 20));

        assertThat(result.items()).isEmpty();
        assertThat(result.total()).isZero();
        verify(requisitionRepository, never()).findAllById(anyList());
        verify(rfqLineRepository, never()).findByRfqIdInOrderByRfqIdAscLineNoAsc(anyList());
        verify(supplierStore, never()).codesFor(anyList());
    }

    @Test
    @DisplayName("建单：非 APPROVED 的申请单不能询价，报 30001")
    void createRequiresApprovedPr() {
        pr.setStatus(PrStatus.SUBMITTED);

        assertThatThrownBy(() -> sourcingService.create(new RfqCreateRequest(1L, List.of("SUP0001"), null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.PR_STATUS_INVALID);
    }

    @Test
    @DisplayName("建单：停用供应商不能受邀，报 50002")
    void createRejectsDisabledSupplier() {
        when(mdmService.supplier("SUP0001")).thenReturn(supplier("SUP0001", false));

        assertThatThrownBy(() -> sourcingService.create(new RfqCreateRequest(1L, List.of("SUP0001"), null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.SUPPLIER_DISABLED);
    }

    @Test
    @DisplayName("建单成功：单据 DRAFT、行来自 PR、PR 转 SOURCING")
    void createWritesRfqAndTransitsPr() {
        when(mdmService.supplier("SUP0001")).thenReturn(supplier("SUP0001", true));
        when(seqGenerator.next("RFQ")).thenReturn("RFQ2026120001");
        when(rfqRepository.save(any(ScRfq.class))).thenAnswer(inv -> {
            ScRfq saved = inv.getArgument(0);
            saved.setId(7L);
            stored.set(saved);
            return saved;
        });
        when(rfqLineRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));

        RfqView view = sourcingService.create(new RfqCreateRequest(1L, List.of("SUP0001"), "2026-12-20T18:00:00+08:00"));

        assertThat(view.no()).isEqualTo("RFQ2026120001");
        assertThat(view.status()).isEqualTo(RfqStatus.DRAFT);
        assertThat(view.deadline()).isNotNull();
        verify(supplierStore).insertAll(7L, List.of("SUP0001"));
        verify(prService).transit(1L, PrStatus.APPROVED, PrStatus.SOURCING);

        ArgumentCaptor<List<ScRfqLine>> captor = ArgumentCaptor.forClass(List.class);
        verify(rfqLineRepository).saveAll(captor.capture());
        assertThat(captor.getValue()).hasSize(1);
        assertThat(captor.getValue().get(0).getItemId()).isEqualTo(11L);
    }

    // ------------------------------------------------------------------ 报价

    @Test
    @DisplayName("报价：未受邀供应商报 40002")
    void quoteRequiresInvitation() {
        when(supplierStore.contains(7L, "SUP9999")).thenReturn(false);

        assertThatThrownBy(() -> sourcingService.recordQuote(7L, quote("SUP9999", LocalDate.now().plusMonths(1))))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.SUPPLIER_NOT_INVITED);
    }

    @Test
    @DisplayName("报价：有效期早于今天报 40001")
    void quoteRejectsExpiredValidUntil() {
        when(supplierStore.contains(7L, "SUP0001")).thenReturn(true);
        when(mdmService.supplier("SUP0001")).thenReturn(supplier("SUP0001", true));

        assertThatThrownBy(() -> sourcingService.recordQuote(7L, quote("SUP0001", LocalDate.now().minusDays(1))))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.QUOTE_EXPIRED);
    }

    @Test
    @DisplayName("报价：物料不在询价范围报 40004")
    void quoteRejectsForeignItem() {
        when(supplierStore.contains(7L, "SUP0001")).thenReturn(true);
        when(mdmService.supplier("SUP0001")).thenReturn(supplier("SUP0001", true));

        QuoteRequest request = new QuoteRequest("SUP0001", LocalDate.now().plusMonths(1), 10,
                List.of(new QuoteRequest.QuoteLineRequest("NOT-EXIST", "1", "1")));
        assertThatThrownBy(() -> sourcingService.recordQuote(7L, request))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.ITEM_NOT_IN_RFQ);
    }

    @Test
    @DisplayName("报价：已定标的供应商不允许改价，报 40005")
    void quoteLockedAfterAward() {
        when(supplierStore.contains(7L, "SUP0001")).thenReturn(true);
        when(mdmService.supplier("SUP0001")).thenReturn(supplier("SUP0001", true));
        when(awardRepository.existsByRfqIdAndSupplierCode(7L, "SUP0001")).thenReturn(true);

        assertThatThrownBy(() -> sourcingService.recordQuote(7L, quote("SUP0001", LocalDate.now().plusMonths(1))))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.QUOTE_DUPLICATED);
    }

    @Test
    @DisplayName("报价成功：行金额 = 单价×数量，总额 = 行之和，RFQ 转 QUOTING")
    void quoteComputesAmounts() {
        when(supplierStore.contains(7L, "SUP0001")).thenReturn(true);
        when(mdmService.supplier("SUP0001")).thenReturn(supplier("SUP0001", true));
        when(awardRepository.existsByRfqIdAndSupplierCode(7L, "SUP0001")).thenReturn(false);
        when(quoteRepository.findByRfqIdAndSupplierCode(7L, "SUP0001")).thenReturn(Optional.empty());

        AtomicReference<ScQuote> savedQuote = new AtomicReference<>();
        when(quoteRepository.save(any(ScQuote.class))).thenAnswer(inv -> {
            ScQuote quote = inv.getArgument(0);
            if (quote.getId() == null) {
                quote.setId(70L);
            }
            quote.setSupplierCode("SUP0001");
            savedQuote.set(quote);
            return quote;
        });
        when(quoteLineRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        when(quoteRepository.findByRfqIdOrderBySupplierCodeAsc(7L)).thenAnswer(inv -> {
            ScQuote quote = savedQuote.get();
            return quote == null ? List.of() : List.of(quote);
        });

        RfqView view = sourcingService.recordQuote(7L, quote("SUP0001", LocalDate.now().plusMonths(1)));

        assertThat(view.quotes()).hasSize(1);
        assertThat(view.quotes().get(0).totalAmount()).isEqualByComparingTo("170.0000");
        assertThat(view.status()).isEqualTo(RfqStatus.QUOTING);

        ArgumentCaptor<List<ScQuoteLine>> captor = ArgumentCaptor.forClass(List.class);
        verify(quoteLineRepository).saveAll(captor.capture());
        assertThat(captor.getValue()).hasSize(1);
        assertThat(captor.getValue().get(0).getAmount()).isEqualByComparingTo("170.0000");
        verify(quoteLineRepository).deleteByQuoteId(70L);
    }

    // ------------------------------------------------------------------ 比价

    @Test
    @DisplayName("比价：报价全部过期报 40003")
    void comparisonRejectsWhenAllExpired() {
        ScQuote expired = new ScQuote();
        expired.setId(70L);
        expired.setRfqId(7L);
        expired.setSupplierCode("SUP0001");
        expired.setValidUntil(LocalDate.now().minusDays(1));
        when(quoteRepository.findByRfqIdOrderBySupplierCodeAsc(7L)).thenReturn(List.of(expired));

        assertThatThrownBy(() -> sourcingService.comparison(7L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.NO_VALID_QUOTE);
    }

    @Test
    @DisplayName("比价：尚无任何报价报 40003")
    void comparisonRejectsWhenNoQuotes() {
        when(quoteRepository.findByRfqIdOrderBySupplierCodeAsc(7L)).thenReturn(List.of());

        assertThatThrownBy(() -> sourcingService.comparison(7L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.NO_VALID_QUOTE);
    }

    @Test
    @DisplayName("比价：加权分最高的供应商被标记为首选")
    void comparisonMarksBestSupplier() {
        ScQuote cheap = quoteEntity(70L, "SUP0001", new BigDecimal("1.0000"));
        ScQuote dear = quoteEntity(71L, "SUP0002", new BigDecimal("1.2000"));
        when(quoteRepository.findByRfqIdOrderBySupplierCodeAsc(7L)).thenReturn(List.of(cheap, dear));
        when(quoteLineRepository.findByQuoteIdInOrderByQuoteIdAscItemCodeAsc(anyList()))
                .thenReturn(List.of(quoteLine(70L, "1.0000"), quoteLine(71L, "1.2000")));
        when(mdmService.supplier("SUP0001")).thenReturn(supplier("SUP0001", true));
        when(mdmService.supplier("SUP0002")).thenReturn(supplier("SUP0002", true));
        when(mdmService.supplierScore("SUP0001")).thenReturn(new SupplierScore("SUP0001",
                new BigDecimal("0.9600"), new BigDecimal("0.9800"), 5L, 10d));
        when(mdmService.supplierScore("SUP0002")).thenReturn(new SupplierScore("SUP0002",
                new BigDecimal("0.9000"), new BigDecimal("0.9500"), 3L, 12d));

        var view = sourcingService.comparison(7L);

        assertThat(view.items()).hasSize(1);
        assertThat(view.items().get(0).bestPrice()).isEqualByComparingTo("1.0000");
        var quotes = view.items().get(0).quotes();
        assertThat(quotes).hasSize(2);
        assertThat(quotes.stream().filter(q -> q.isRecommended()).map(q -> q.supplierCode()))
                .containsExactly("SUP0001");
        assertThat(view.aiRecommendation()).isNull();
    }

    // ------------------------------------------------------------------ 定标 / 关闭

    @Test
    @DisplayName("定标：选中的供应商没有该物料有效报价报 40003")
    void awardRequiresQuoteForItem() {
        ScQuote cheap = quoteEntity(70L, "SUP0001", new BigDecimal("1.0000"));
        when(quoteRepository.findByRfqIdOrderBySupplierCodeAsc(7L)).thenReturn(List.of(cheap));
        when(quoteLineRepository.findByQuoteIdInOrderByQuoteIdAscItemCodeAsc(anyList()))
                .thenReturn(List.of(quoteLine(70L, "1.0000")));
        when(mdmService.supplier("SUP0001")).thenReturn(supplier("SUP0001", true));
        when(mdmService.supplierScore("SUP0001")).thenReturn(new SupplierScore("SUP0001",
                new BigDecimal("0.9600"), new BigDecimal("0.9800"), 5L, 10d));

        AwardRequest request = new AwardRequest(List.of(
                new AwardRequest.Selection("CAP-0402-10UF-25V", "SUP0002", "1.0000", "mgr01", "便宜")));

        assertThatThrownBy(() -> sourcingService.award(7L, request))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.NO_VALID_QUOTE);
    }

    @Test
    @DisplayName("关闭：已关闭的询价单再关闭报 30001")
    void closeRejectsClosedRfq() {
        rfq.setStatus(RfqStatus.CLOSED);

        assertThatThrownBy(() -> sourcingService.close(7L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.PR_STATUS_INVALID);
    }

    @Test
    @DisplayName("关闭成功：状态落 CLOSED 并保存")
    void closeSetsClosed() {
        when(rfqRepository.save(any(ScRfq.class))).thenAnswer(inv -> inv.getArgument(0));

        RfqView view = sourcingService.close(7L);

        assertThat(view.status()).isEqualTo(RfqStatus.CLOSED);
        verify(rfqRepository, atLeastOnce()).save(any(ScRfq.class));
    }

    // ------------------------------------------------------------------ 工具

    private ScRfqLine rfqLine() {
        ScRfqLine line = new ScRfqLine();
        line.setId(200L);
        line.setRfqId(7L);
        line.setLineNo(1);
        line.setItemId(11L);
        line.setQty(new BigDecimal("100.0000"));
        return line;
    }

    private ScQuote quoteEntity(Long id, String supplierCode, BigDecimal unitPrice) {
        ScQuote quote = new ScQuote();
        quote.setId(id);
        quote.setRfqId(7L);
        quote.setSupplierCode(supplierCode);
        quote.setStatus("SUBMITTED");
        quote.setValidUntil(LocalDate.now().plusMonths(1));
        quote.setLeadTimeDays(10);
        quote.setTotalAmount(new BigDecimal("100.0000"));
        quote.setSource("MANUAL");
        return quote;
    }

    private ScQuoteLine quoteLine(Long quoteId, String unitPrice) {
        ScQuoteLine line = new ScQuoteLine();
        line.setId(quoteId * 10);
        line.setQuoteId(quoteId);
        line.setItemId(11L);
        line.setItemCode("CAP-0402-10UF-25V");
        line.setUnitPrice(new BigDecimal(unitPrice));
        line.setQty(new BigDecimal("100.0000"));
        line.setAmount(new BigDecimal(unitPrice).multiply(new BigDecimal("100.0000")));
        line.setLeadTimeDays(10);
        return line;
    }

    private QuoteRequest quote(String supplierCode, LocalDate validUntil) {
        return new QuoteRequest(supplierCode, validUntil, 10,
                List.of(new QuoteRequest.QuoteLineRequest("CAP-0402-10UF-25V", "1.7000", "100")));
    }

    private SupplierView supplier(String code, boolean enabled) {
        return new SupplierView(1L, code, "供应商" + code, null, null, 30, 10,
                new BigDecimal("4.5"), enabled, List.of());
    }

}
