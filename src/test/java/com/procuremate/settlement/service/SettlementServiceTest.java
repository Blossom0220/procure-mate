package com.procuremate.settlement.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.mdm.api.dto.SupplierView;
import com.procuremate.mdm.service.MdmService;
import com.procuremate.platform.seq.BizSeqGenerator;
import com.procuremate.po.domain.PoLine;
import com.procuremate.po.domain.PoOrder;
import com.procuremate.po.domain.PoStatus;
import com.procuremate.po.infra.PoLineRepository;
import com.procuremate.po.infra.PoOrderRepository;
import com.procuremate.settlement.api.dto.InvoiceRegisterRequest;
import com.procuremate.settlement.api.dto.InvoiceView;
import com.procuremate.settlement.api.dto.MatchDiffView;
import com.procuremate.settlement.api.dto.MatchView;
import com.procuremate.settlement.domain.InvoiceStatus;
import com.procuremate.settlement.domain.MatchResult;
import com.procuremate.settlement.domain.StInvoice;
import com.procuremate.settlement.domain.StMatchResult;
import com.procuremate.settlement.infra.StInvoiceRepository;
import com.procuremate.settlement.infra.StMatchResultRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 对账服务单测：登记校验、三单比对口径（含容差与累计口径）、差异不阻断但落库、
 * 以及 docs/07 边界 23–25 的三条硬要求。
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class SettlementServiceTest {

    @Mock private StInvoiceRepository invoiceRepository;
    @Mock private StMatchResultRepository matchRepository;
    @Mock private PoOrderRepository orderRepository;
    @Mock private PoLineRepository lineRepository;
    @Mock private MdmService mdmService;
    @Mock private com.procuremate.mdm.infra.MdmItemRepository itemRepository;
    @Mock private BizSeqGenerator seqGenerator;

    private SettlementService service() {
        SettlementService service = new SettlementService(invoiceRepository, matchRepository, orderRepository,
                lineRepository, mdmService, itemRepository, seqGenerator, new ObjectMapper(),
                new BigDecimal("0.02"), new BigDecimal("0.01"));
        lenient().when(invoiceRepository.save(any(StInvoice.class))).thenAnswer(inv -> {
            StInvoice i = inv.getArgument(0);
            if (i.getId() == null) {
                i.setId(501L);
            }
            return i;
        });
        lenient().when(matchRepository.save(any(StMatchResult.class))).thenAnswer(inv -> {
            StMatchResult r = inv.getArgument(0);
            r.setId(1L);
            return r;
        });
        lenient().when(mdmService.supplier(anyString()))
                .thenReturn(new SupplierView(1L, "SUP0001", "深圳华创电子", null, null, 30, 7,
                        new BigDecimal("4.5"), true, List.of()));
        return service;
    }

    // ------------------------------------------------------------------ 登记

    @Test
    @DisplayName("登记：单号由序列生成、供应商取自订单、无差异时 warning 为空")
    void registerHappyPath() {
        PoOrder order = order("PO2026120001", 3240, "SUP0001");
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order));
        when(invoiceRepository.findByPoIdOrderByIdAsc(301L)).thenReturn(List.of());
        when(seqGenerator.next("INV")).thenReturn("INV2026120001");

        InvoiceView view = service().register(request(301L, "3240.0000", "0.0000"));

        assertThat(view.no()).isEqualTo("INV2026120001");
        assertThat(view.status()).isEqualTo(InvoiceStatus.REGISTERED.name());
        assertThat(view.supplierCode()).isEqualTo("SUP0001");
        assertThat(view.supplierName()).isEqualTo("深圳华创电子");
        assertThat(view.poNo()).isEqualTo("PO2026120001");
        assertThat(view.netAmount()).isEqualByComparingTo("3240");
        assertThat(view.warning()).isNull();
        assertThat(view.match()).isNull();

        ArgumentCaptor<StInvoice> saved = ArgumentCaptor.forClass(StInvoice.class);
        verify(invoiceRepository).save(saved.capture());
        assertThat(saved.getValue().getInvoiceNo()).isEqualTo("04412001");
        assertThat(saved.getValue().getInvoiceDate()).isEqualTo(LocalDate.of(2026, 12, 25));
    }

    @Test
    @DisplayName("登记：PO 不存在或已取消 → 70002")
    void registerRequiresValidOrder() {
        when(orderRepository.findById(999L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service().register(request(999L, "100.0000", "0.0000")))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.INVOICE_PO_MISMATCH));

        PoOrder cancelled = order("PO2026120009", 100, "SUP0001");
        cancelled.setStatus(PoStatus.CANCELLED);
        when(orderRepository.findById(302L)).thenReturn(Optional.of(cancelled));
        assertThatThrownBy(() -> service().register(request(302L, "100.0000", "0.0000")))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.INVOICE_PO_MISMATCH));
    }

    @Test
    @DisplayName("登记：累计开票超过订单金额 110% 只告警不阻断（docs/07 边界 25）")
    void registerWarnsOnOverInvoicing() {
        PoOrder order = order("PO2026120001", 3240, "SUP0001");
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order));
        StInvoice existing = invoice(600L, 301L, "3000.0000", "0.0000", InvoiceStatus.REGISTERED);
        when(invoiceRepository.findByPoIdOrderByIdAsc(301L)).thenReturn(List.of(existing));
        when(seqGenerator.next("INV")).thenReturn("INV2026120002");

        // 3000 + 600 = 3600 > 3240 × 1.1 = 3564
        InvoiceView view = service().register(request(301L, "600.0000", "0.0000"));

        assertThat(view.warning()).contains("110%");
        assertThat(view.status()).isEqualTo(InvoiceStatus.REGISTERED.name());
    }

    // ------------------------------------------------------------------ 匹配

    @Test
    @DisplayName("匹配：全收 + 全额开票 → MATCHED，发票状态同步推进")
    void matchMatched() {
        PoOrder order = order("PO2026120001", 3240, "SUP0001");
        PoLine line = line(11L, 200, "16.2000", 200);
        StInvoice inv = invoice(501L, 301L, "3240.0000", "0.0000", InvoiceStatus.REGISTERED);
        when(invoiceRepository.findById(501L)).thenReturn(Optional.of(inv));
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order));
        when(lineRepository.findByPoIdOrderByLineNoAsc(301L)).thenReturn(List.of(line));
        when(itemRepository.findAllById(List.of(7L))).thenReturn(List.of());
        when(invoiceRepository.findByPoIdOrderByIdAsc(301L)).thenReturn(List.of(inv));

        MatchView view = service().match(501L);

        assertThat(view.result()).isEqualTo(MatchResult.MATCHED);
        assertThat(view.status()).isEqualTo(InvoiceStatus.MATCHED.name());
        assertThat(view.receivedAmount()).isEqualByComparingTo("3240");
        assertThat(view.invoicedAmount()).isEqualByComparingTo("3240");
        assertThat(view.tolerance().qtyPct()).isEqualByComparingTo("0.02");
        assertThat(view.tolerance().amountPct()).isEqualByComparingTo("0.01");
        assertThat(view.diffDetail()).singleElement().satisfies(d -> {
            assertThat(d.poQty()).isEqualByComparingTo("200");
            assertThat(d.grQty()).isEqualByComparingTo("200");
            assertThat(d.invoicedQty()).isEqualByComparingTo("200");
            assertThat(d.diffQty()).isEqualByComparingTo("0");
        });
        verify(invoiceRepository).save(argThat(i -> InvoiceStatus.MATCHED == i.getStatus()));
    }

    @Test
    @DisplayName("匹配：差 1 分钱在 1% 容差内 → MATCHED（docs/07 边界 23）")
    void matchToleratesOneCent() {
        PoOrder order = order("PO2026120001", 3240, "SUP0001");
        StInvoice inv = invoice(501L, 301L, "3240.0100", "0.0000", InvoiceStatus.REGISTERED);
        when(invoiceRepository.findById(501L)).thenReturn(Optional.of(inv));
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order));
        when(lineRepository.findByPoIdOrderByLineNoAsc(301L)).thenReturn(List.of(line(11L, 200, "16.2000", 200)));
        when(itemRepository.findAllById(List.of(7L))).thenReturn(List.of());
        when(invoiceRepository.findByPoIdOrderByIdAsc(301L)).thenReturn(List.of(inv));

        assertThat(service().match(501L).result()).isEqualTo(MatchResult.MATCHED);
    }

    @Test
    @DisplayName("匹配：部分收货就开全款发票 → QTY_DIFF，抛 70001 但差异已落库、状态已标记")
    void matchPartialReceiptYieldsQtyDiff() {
        PoOrder order = order("PO2026120001", 3240, "SUP0001");
        StInvoice inv = invoice(501L, 301L, "3240.0000", "0.0000", InvoiceStatus.REGISTERED);
        when(invoiceRepository.findById(501L)).thenReturn(Optional.of(inv));
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order));
        when(lineRepository.findByPoIdOrderByLineNoAsc(301L)).thenReturn(List.of(line(11L, 200, "16.2000", 100)));
        when(itemRepository.findAllById(List.of(7L))).thenReturn(List.of());
        when(invoiceRepository.findByPoIdOrderByIdAsc(301L)).thenReturn(List.of(inv));

        assertThatThrownBy(() -> service().match(501L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    BizException err = (BizException) e;
                    assertThat(err.getErrorCode()).isEqualTo(ErrorCode.MATCH_HAS_DIFF);
                    MatchView data = (MatchView) err.getData();
                    assertThat(data.result()).isEqualTo(MatchResult.QTY_DIFF);
                    assertThat(data.diffDetail()).singleElement().satisfies(d -> {
                        assertThat(d.poQty()).isEqualByComparingTo("200");
                        assertThat(d.grQty()).isEqualByComparingTo("100");
                        assertThat(d.invoicedQty()).isEqualByComparingTo("200");
                        assertThat(d.diffQty()).isEqualByComparingTo("100");
                    });
                });
        // noRollbackFor：差异记录与发票状态必须已经写下去
        verify(matchRepository).save(argThat(r -> MatchResult.QTY_DIFF == r.getResult()
                && r.getDiffDetail() != null && r.getDiffDetail().contains("CAP-0402-10UF-25V")));
        verify(invoiceRepository).save(argThat(i -> InvoiceStatus.MISMATCH == i.getStatus()));
    }

    @Test
    @DisplayName("匹配：全收但发票金额超 1% → AMOUNT_DIFF")
    void matchAmountDiff() {
        PoOrder order = order("PO2026120001", 3240, "SUP0001");
        StInvoice inv = invoice(501L, 301L, "3600.0000", "0.0000", InvoiceStatus.REGISTERED);
        when(invoiceRepository.findById(501L)).thenReturn(Optional.of(inv));
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order));
        when(lineRepository.findByPoIdOrderByLineNoAsc(301L)).thenReturn(List.of(line(11L, 200, "16.2000", 200)));
        when(itemRepository.findAllById(List.of(7L))).thenReturn(List.of());
        when(invoiceRepository.findByPoIdOrderByIdAsc(301L)).thenReturn(List.of(inv));

        assertThatThrownBy(() -> service().match(501L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((MatchView) ((BizException) e).getData()).result())
                        .isEqualTo(MatchResult.AMOUNT_DIFF));
    }

    @Test
    @DisplayName("匹配：分次开票按 PO 累计口径，第二张补足后判 MATCHED")
    void matchIsCumulativeAcrossInvoices() {
        PoOrder order = order("PO2026120001", 3240, "SUP0001");
        StInvoice first = invoice(500L, 301L, "1620.0000", "0.0000", InvoiceStatus.MISMATCH);
        StInvoice second = invoice(501L, 301L, "1620.0000", "0.0000", InvoiceStatus.REGISTERED);
        when(invoiceRepository.findById(501L)).thenReturn(Optional.of(second));
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order));
        when(lineRepository.findByPoIdOrderByLineNoAsc(301L)).thenReturn(List.of(line(11L, 200, "16.2000", 200)));
        when(itemRepository.findAllById(List.of(7L))).thenReturn(List.of());
        when(invoiceRepository.findByPoIdOrderByIdAsc(301L)).thenReturn(List.of(first, second));

        MatchView view = service().match(501L);

        assertThat(view.result()).isEqualTo(MatchResult.MATCHED);
        assertThat(view.invoicedAmount()).isEqualByComparingTo("3240");
    }

    @Test
    @DisplayName("匹配：无已过账收货记录 → 70002，不写匹配结果")
    void matchWithoutReceipt() {
        PoOrder order = order("PO2026120001", 3240, "SUP0001");
        StInvoice inv = invoice(501L, 301L, "3240.0000", "0.0000", InvoiceStatus.REGISTERED);
        when(invoiceRepository.findById(501L)).thenReturn(Optional.of(inv));
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order));
        when(lineRepository.findByPoIdOrderByLineNoAsc(301L)).thenReturn(List.of(line(11L, 200, "16.2000", 0)));

        assertThatThrownBy(() -> service().match(501L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.INVOICE_PO_MISMATCH));
        verify(matchRepository, never()).save(any());
    }

    @Test
    @DisplayName("匹配：已付款发票不可重算 → 30001；发票不存在 → 10004")
    void matchGuards() {
        StInvoice paid = invoice(502L, 301L, "100.0000", "0.0000", InvoiceStatus.PAID);
        when(invoiceRepository.findById(502L)).thenReturn(Optional.of(paid));
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order("PO2026120001", 3240, "SUP0001")));
        assertThatThrownBy(() -> service().match(502L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PR_STATUS_INVALID));

        when(invoiceRepository.findById(503L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service().match(503L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
    }

    // ------------------------------------------------------------------ 详情

    @Test
    @DisplayName("详情：带出最近一次匹配结果与差异明细，容差随配置回显")
    void detailCarriesLatestMatch() throws Exception {
        PoOrder order = order("PO2026120001", 3240, "SUP0001");
        StInvoice inv = invoice(501L, 301L, "3240.0000", "324.0000", InvoiceStatus.MISMATCH);
        StMatchResult record = new StMatchResult();
        record.setId(9L);
        record.setInvoiceId(501L);
        record.setPoId(301L);
        record.setResult(MatchResult.AMOUNT_DIFF);
        record.setDiffDetail(new ObjectMapper().writeValueAsString(List.of(
                new MatchDiffView("CAP-0402-10UF-25V", "贴片电容", new BigDecimal("200.0000"),
                        new BigDecimal("200.0000"), new BigDecimal("200.0000"), new BigDecimal("0.0000"),
                        new BigDecimal("16.2000")))));
        record.setCreatedAt(LocalDateTime.of(2026, 12, 8, 15, 0));
        when(invoiceRepository.findById(501L)).thenReturn(Optional.of(inv));
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order));
        when(matchRepository.findByInvoiceIdOrderByIdDesc(501L)).thenReturn(List.of(record));
        when(invoiceRepository.findByPoIdOrderByIdAsc(301L)).thenReturn(List.of(inv));

        InvoiceView view = service().detail(501L);

        assertThat(view.netAmount()).isEqualByComparingTo("2916");
        assertThat(view.match()).isNotNull();
        assertThat(view.match().result()).isEqualTo(MatchResult.AMOUNT_DIFF);
        assertThat(view.match().diffDetail()).singleElement()
                .satisfies(d -> assertThat(d.itemName()).isEqualTo("贴片电容"));
        assertThat(view.status()).isEqualTo(InvoiceStatus.MISMATCH.name());
    }

    // ------------------------------------------------------------------ 夹具

    private InvoiceRegisterRequest request(Long poId, String amount, String tax) {
        return new InvoiceRegisterRequest(poId, new BigDecimal(amount), new BigDecimal(tax),
                LocalDate.of(2026, 12, 25), " 04412001 ");
    }

    private PoOrder order(String no, int total, String supplierCode) {
        PoOrder order = new PoOrder();
        order.setId(301L);
        order.setNo(no);
        order.setSupplierCode(supplierCode);
        order.setStatus(PoStatus.RECEIVED);
        order.setTotalAmount(new BigDecimal(total).setScale(4));
        return order;
    }

    private PoLine line(Long id, int qty, String unitPrice, int received) {
        PoLine line = new PoLine();
        line.setId(id);
        line.setPoId(301L);
        line.setLineNo(1);
        line.setItemId(7L);
        line.setItemCode("CAP-0402-10UF-25V");
        line.setQty(new BigDecimal(qty).setScale(4));
        line.setUnitPrice(new BigDecimal(unitPrice));
        line.setAmount(new BigDecimal(unitPrice).multiply(new BigDecimal(qty)).setScale(4));
        line.setReceivedQty(new BigDecimal(received).setScale(4));
        return line;
    }

    private StInvoice invoice(Long id, Long poId, String amount, String tax, InvoiceStatus status) {
        StInvoice invoice = new StInvoice();
        invoice.setId(id);
        invoice.setNo("INV202612000" + id);
        invoice.setPoId(poId);
        invoice.setSupplierCode("SUP0001");
        invoice.setAmount(new BigDecimal(amount));
        invoice.setTaxAmount(new BigDecimal(tax));
        invoice.setInvoiceDate(LocalDate.of(2026, 12, 25));
        invoice.setStatus(status);
        invoice.setCreatedAt(LocalDateTime.of(2026, 12, 8, 9, 0));
        invoice.setCreatedBy("buyer");
        invoice.setVersion(0);
        return invoice;
    }
}
