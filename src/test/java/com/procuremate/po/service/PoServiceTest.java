package com.procuremate.po.service;

import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.mdm.api.dto.SupplierView;
import com.procuremate.mdm.domain.MdmItem;
import com.procuremate.mdm.infra.MdmItemRepository;
import com.procuremate.mdm.service.MdmService;
import com.procuremate.platform.seq.BizSeqGenerator;
import com.procuremate.po.api.dto.PoCreateRequest;
import com.procuremate.po.api.dto.PoView;
import com.procuremate.po.domain.PoLine;
import com.procuremate.po.domain.PoOrder;
import com.procuremate.po.domain.PoStatus;
import com.procuremate.po.infra.PoChangeLogStore;
import com.procuremate.po.infra.PoLineRepository;
import com.procuremate.po.infra.PoOrderRepository;
import com.procuremate.pr.domain.PrLine;
import com.procuremate.pr.domain.PrRequisition;
import com.procuremate.pr.domain.PrStatus;
import com.procuremate.pr.infra.PrRequisitionRepository;
import com.procuremate.pr.service.PrService;
import com.procuremate.sourcing.domain.ScAward;
import com.procuremate.sourcing.domain.ScRfq;
import com.procuremate.sourcing.domain.ScRfqLine;
import com.procuremate.sourcing.infra.ScAwardRepository;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 采购订单服务单测：来源校验、金额口径、订单号、状态机、重复下单与差异留痕。
 *
 * <p>只覆盖服务层分支；事务与 SQL 约束边界靠 {@code tools/verify-b5a.ps1}
 * 与 MySQL 的 check/FK 兜底（与 B3/B4 同一套分层策略）。
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class PoServiceTest {

    @Mock
    private PoOrderRepository orderRepository;
    @Mock
    private PoLineRepository lineRepository;
    @Mock
    private PoChangeLogStore changeLogStore;
    @Mock
    private ScRfqRepository rfqRepository;
    @Mock
    private ScRfqLineRepository rfqLineRepository;
    @Mock
    private ScAwardRepository awardRepository;
    @Mock
    private PrService prService;
    @Mock
    private PrRequisitionRepository prRequisitionRepository;
    @Mock
    private MdmService mdmService;
    @Mock
    private MdmItemRepository itemRepository;
    @Mock
    private BizSeqGenerator seqGenerator;

    @InjectMocks
    private PoService poService;

    private SupplierView supplier;

    @BeforeEach
    void setUp() {
        supplier = new SupplierView(1L, "SUP0001", "华强电子", null, null, 30, 7, new BigDecimal("4.5"), true, List.of());
    }

    // ------------------------------------------------------------------ 建单来源

    @Test
    @DisplayName("由 RFQ 下单：只取本供应商标的行，单价取定标价，金额=单价×询价数量")
    void createFromRfqUsesAwardPriceAndRfqQty() {
        stubSupplier();
        ScRfq rfq = rfq(201L, 101L);
        when(rfqRepository.findById(201L)).thenReturn(Optional.of(rfq));
        when(awardRepository.findByRfqIdOrderByItemIdAsc(201L)).thenReturn(List.of(
                award(1L, "SUP0001", "0.0810"),
                award(2L, "SUP0099", "0.5000")));
        when(rfqLineRepository.findByRfqIdOrderByLineNoAsc(201L)).thenReturn(List.of(
                rfqLine(1L, "200"), rfqLine(2L, "100")));
        MdmItem item = item(1L, "CAP-0402-10UF-25V", "贴片电容 10uF 25V 0402");
        when(itemRepository.findAllById(anyList())).thenReturn(List.of(item));
        stubPrNo(101L, "PR2026120001");
        stubNoDuplicate();
        stubSeq("PO2026120001");
        stubSave();

        PoView view = poService.create(new PoCreateRequest(201L, null, "SUP0001", null, null));

        assertThat(view.status()).isEqualTo(PoStatus.DRAFT);
        assertThat(view.source()).isEqualTo("RFQ");
        assertThat(view.no()).isEqualTo("PO2026120001");
        assertThat(view.rfqId()).isEqualTo(201L);
        assertThat(view.prId()).isEqualTo(101L);
        assertThat(view.lines()).hasSize(1);
        assertThat(view.lines().get(0).itemCode()).isEqualTo("CAP-0402-10UF-25V");
        assertThat(view.lines().get(0).qty()).isEqualByComparingTo("200.0000");
        assertThat(view.lines().get(0).unitPrice()).isEqualByComparingTo("0.0810");
        assertThat(view.totalAmount()).isEqualByComparingTo("16.2000");
        assertThat(view.receiveProgress()).isEqualByComparingTo("0.0000");
        verify(prService, never()).transit(any(), anyString(), anyString());
        verify(changeLogStore, never()).record(any(), anyString(), any(), any(), anyString());
    }

    @Test
    @DisplayName("由 RFQ 下单：该供应商没有定标行 → 50003")
    void createFromRfqWithoutAwardFails() {
        stubSupplier();
        when(rfqRepository.findById(201L)).thenReturn(Optional.of(rfq(201L, 101L)));
        when(awardRepository.findByRfqIdOrderByItemIdAsc(201L))
                .thenReturn(List.of(award(1L, "SUP0099", "0.5")));
        stubNoDuplicate();

        assertThatThrownBy(() -> poService.create(new PoCreateRequest(201L, null, "SUP0001", null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.AWARD_MISSING);
    }

    @Test
    @DisplayName("供应商已停用 → 50002，先于来源校验报错")
    void createWithDisabledSupplierFails() {
        SupplierView disabled = new SupplierView(1L, "SUP0001", "华强电子", null, null, 30, 7,
                new BigDecimal("4.5"), false, List.of());
        when(mdmService.supplier("SUP0001")).thenReturn(disabled);

        assertThatThrownBy(() -> poService.create(new PoCreateRequest(201L, null, "SUP0001", null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.SUPPLIER_DISABLED);
    }

    @Test
    @DisplayName("rfqId 与 prId 必须且只能给一个 → 10001")
    void createRequiresExactlyOneSource() {
        assertThatThrownBy(() -> poService.create(new PoCreateRequest(null, null, "SUP0001", null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.PARAM_INVALID);
        assertThatThrownBy(() -> poService.create(new PoCreateRequest(1L, 2L, "SUP0001", null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.PARAM_INVALID);
        verifyNoInteractions(mdmService);
    }

    @Test
    @DisplayName("由 PR 下单：单价取预估价，成功后 PR → ORDERED")
    void createFromPrTransitsRequisition() {
        stubSupplier();
        PrRequisition pr = pr(101L, PrStatus.APPROVED, "100.0000");
        List<PrLine> lines = List.of(prLine(1, 1L, "CAP-0402-10UF-25V", "200", "0.0810"));
        when(prService.snapshot(101L)).thenReturn(new PrService.Snapshot(pr, lines));
        when(itemRepository.findAllById(anyList()))
                .thenReturn(List.of(item(1L, "CAP-0402-10UF-25V", "贴片电容")));
        when(orderRepository.findByPrIdAndSupplierCodeAndStatusNot(101L, "SUP0001", PoStatus.CANCELLED))
                .thenReturn(List.of());
        stubPrNo(101L, "PR2026120001");
        stubSeq("PO2026120002");
        stubSave();

        PoView view = poService.create(new PoCreateRequest(null, 101L, "SUP0001", null, " 急件 "));

        assertThat(view.source()).isEqualTo("PR");
        assertThat(view.remark()).isEqualTo("急件");
        assertThat(view.totalAmount()).isEqualByComparingTo("16.2000");
        verify(prService).transit(101L, null, PrStatus.ORDERED);
    }

    @Test
    @DisplayName("由 PR 下单：状态不是 APPROVED/SOURCING → 30001")
    void createFromPrRequiresApprovedStatus() {
        stubSupplier();
        when(prService.snapshot(101L)).thenReturn(new PrService.Snapshot(
                pr(101L, PrStatus.DRAFT, "100"), List.of(prLine(1, 1L, "ITEM", "1", "1"))));

        assertThatThrownBy(() -> poService.create(new PoCreateRequest(null, 101L, "SUP0001", null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.PR_STATUS_INVALID);
    }

    @Test
    @DisplayName("由 PR 下单：明细为空 → 30002")
    void createFromEmptyPrFails() {
        stubSupplier();
        when(prService.snapshot(101L)).thenReturn(new PrService.Snapshot(
                pr(101L, PrStatus.APPROVED, "0"), List.of()));

        assertThatThrownBy(() -> poService.create(new PoCreateRequest(null, 101L, "SUP0001", null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.PR_LINES_EMPTY);
    }

    // ------------------------------------------------------------------ 金额与重复

    @Test
    @DisplayName("数量 <= 0 → 50001，且不落库")
    void createWithZeroQtyFails() {
        stubSupplier();
        when(rfqRepository.findById(201L)).thenReturn(Optional.of(rfq(201L, 101L)));
        when(awardRepository.findByRfqIdOrderByItemIdAsc(201L))
                .thenReturn(List.of(award(1L, "SUP0001", "1")));
        when(rfqLineRepository.findByRfqIdOrderByLineNoAsc(201L)).thenReturn(List.of(rfqLine(1L, "0")));
        stubNoDuplicate();

        assertThatThrownBy(() -> poService.create(new PoCreateRequest(201L, null, "SUP0001", null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.PO_AMOUNT_INVALID);
        verify(orderRepository, never()).save(any());
    }

    @Test
    @DisplayName("单价为负 → 50001")
    void createWithNegativePriceFails() {
        stubSupplier();
        when(rfqRepository.findById(201L)).thenReturn(Optional.of(rfq(201L, 101L)));
        when(awardRepository.findByRfqIdOrderByItemIdAsc(201L))
                .thenReturn(List.of(award(1L, "SUP0001", "-0.01")));
        when(rfqLineRepository.findByRfqIdOrderByLineNoAsc(201L)).thenReturn(List.of(rfqLine(1L, "10")));
        stubNoDuplicate();

        assertThatThrownBy(() -> poService.create(new PoCreateRequest(201L, null, "SUP0001", null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.PO_AMOUNT_INVALID);
    }

    @Test
    @DisplayName("同一 RFQ + 供应商已有未取消订单 → 30001，提示已有单号")
    void createDuplicatedRfqOrderFails() {
        stubSupplier();
        when(rfqRepository.findById(201L)).thenReturn(Optional.of(rfq(201L, 101L)));
        PoOrder existing = order(300L, "PO2026120001", PoStatus.DRAFT);
        lenient().when(orderRepository.findByRfqIdAndSupplierCodeAndStatusNot(201L, "SUP0001", PoStatus.CANCELLED))
                .thenReturn(List.of(existing));

        assertThatThrownBy(() -> poService.create(new PoCreateRequest(201L, null, "SUP0001", null, null)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("PO2026120001");
    }

    @Test
    @DisplayName("PR 已下单（状态 ORDERED）→ 先报已有单号，而不是笼统的状态错误")
    void createDuplicatedPrOrderReportsExistingNo() {
        stubSupplier();
        PoOrder existing = order(301L, "PO2026120009", PoStatus.DRAFT);
        when(orderRepository.findByPrIdAndSupplierCodeAndStatusNot(101L, "SUP0001", PoStatus.CANCELLED))
                .thenReturn(List.of(existing));

        assertThatThrownBy(() -> poService.create(new PoCreateRequest(null, 101L, "SUP0001", null, null)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("PO2026120009");
    }

    @Test
    @DisplayName("订单金额与 PR 预估差异 >20% → 写 po_change_log，但不阻断")
    void createLogsPrAmountGap() {
        stubSupplier();
        PrRequisition pr = pr(101L, PrStatus.APPROVED, "10.0000");
        when(prService.snapshot(101L)).thenReturn(new PrService.Snapshot(pr,
                List.of(prLine(1, 1L, "ITEM", "200", "1.0000"))));
        when(itemRepository.findAllById(anyList())).thenReturn(List.of(item(1L, "ITEM", "物料")));
        when(orderRepository.findByPrIdAndSupplierCodeAndStatusNot(101L, "SUP0001", PoStatus.CANCELLED))
                .thenReturn(List.of());
        when(prRequisitionRepository.findById(101L)).thenReturn(Optional.of(pr));
        stubSeq("PO2026120003");
        stubSave();

        poService.create(new PoCreateRequest(null, 101L, "SUP0001", null, null));

        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(changeLogStore).record(any(), anyString(), any(), any(), reason.capture());
        assertThat(reason.getValue()).contains("差异").contains("%");
    }

    // ------------------------------------------------------------------ 状态机

    @Test
    @DisplayName("submit 只接受 DRAFT，成功推进到 PENDING_APPROVAL")
    void submitOnlyFromDraft() {
        PoOrder draft = order(300L, "PO2026120001", PoStatus.DRAFT);
        when(orderRepository.findById(300L)).thenReturn(Optional.of(draft));
        when(lineRepository.findByPoIdOrderByLineNoAsc(300L)).thenReturn(List.of());
        when(orderRepository.save(any(PoOrder.class))).thenAnswer(inv -> inv.getArgument(0));
        stubPrNoNull();
        stubSupplier();

        PoView view = poService.submit(300L);
        assertThat(view.status()).isEqualTo(PoStatus.PENDING_APPROVAL);
    }

    @Test
    @DisplayName("approve 只接受 PENDING_APPROVAL")
    void approveRequiresPending() {
        PoOrder approved = order(300L, "PO2026120001", PoStatus.APPROVED);
        when(orderRepository.findById(300L)).thenReturn(Optional.of(approved));

        assertThatThrownBy(() -> poService.approve(300L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.PR_STATUS_INVALID);
    }

    @Test
    @DisplayName("cancel：已收货 → 50004")
    void cancelWithReceiptFails() {
        PoOrder approved = order(300L, "PO2026120001", PoStatus.PARTIAL_RECEIVED);
        when(orderRepository.findById(300L)).thenReturn(Optional.of(approved));
        PoLine line = poLine(1L, 300L, "10", "5");
        when(lineRepository.findByPoIdOrderByLineNoAsc(300L)).thenReturn(List.of(line));

        assertThatThrownBy(() -> poService.cancel(300L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.PO_HAS_RECEIPT);
    }

    @Test
    @DisplayName("cancel：已取消订单再取消 → 30001")
    void cancelCancelledFails() {
        PoOrder cancelled = order(300L, "PO2026120001", PoStatus.CANCELLED);
        when(orderRepository.findById(300L)).thenReturn(Optional.of(cancelled));
        when(lineRepository.findByPoIdOrderByLineNoAsc(300L)).thenReturn(List.of());

        assertThatThrownBy(() -> poService.cancel(300L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.PR_STATUS_INVALID);
    }

    // ------------------------------------------------------------------ 查询

    @Test
    @DisplayName("详情：收货进度 = 已收数量 / 订单数量")
    void detailComputesReceiveProgress() {
        PoOrder order = order(300L, "PO2026120001", PoStatus.PARTIAL_RECEIVED);
        order.setPrId(101L);
        order.setTotalAmount(new BigDecimal("20.0000"));
        when(orderRepository.findById(300L)).thenReturn(Optional.of(order));
        when(lineRepository.findByPoIdOrderByLineNoAsc(300L))
                .thenReturn(List.of(poLine(1L, 300L, "200", "50")));
        when(itemRepository.findAllById(anyList())).thenReturn(List.of(item(1L, "ITEM", "物料")));
        stubPrNo(101L, "PR2026120001");
        stubSupplier();

        PoView view = poService.detail(300L);

        assertThat(view.supplierName()).isEqualTo("华强电子");
        assertThat(view.receiveProgress()).isEqualByComparingTo("0.2500");
        assertThat(view.lines().get(0).receivedQty()).isEqualByComparingTo("50.0000");
    }

    @Test
    @DisplayName("详情：订单不存在 → 10004")
    void detailMissingOrderFails() {
        when(orderRepository.findById(404L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> poService.detail(404L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    @DisplayName("列表：空页直接返回，不去查明细")
    void listEmptyPage() {
        when(orderRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(org.springframework.data.domain.Page.empty());

        PageResult<PoView> page = poService.list(null, null, null, null, PageQuery.of(1, 20));

        assertThat(page.items()).isEmpty();
        assertThat(page.total()).isZero();
        verify(lineRepository, never()).findByPoIdInOrderByPoIdAscLineNoAsc(anyList());
    }

    // ------------------------------------------------------------------ 夹具

    private void stubSupplier() {
        when(mdmService.supplier("SUP0001")).thenReturn(supplier);
    }

    private void stubNoDuplicate() {
        lenient().when(orderRepository.findByRfqIdAndSupplierCodeAndStatusNot(201L, "SUP0001", PoStatus.CANCELLED))
                .thenReturn(List.of());
    }

    private void stubSeq(String no) {
        when(seqGenerator.next("PO")).thenReturn(no);
    }

    private void stubSave() {
        when(orderRepository.save(any(PoOrder.class))).thenAnswer(inv -> {
            PoOrder saved = inv.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(300L);
            }
            return saved;
        });
    }

    private void stubPrNo(Long prId, String no) {
        PrRequisition pr = new PrRequisition();
        pr.setId(prId);
        pr.setNo(no);
        when(prRequisitionRepository.findById(prId)).thenReturn(Optional.of(pr));
    }

    private void stubPrNoNull() {
        // submit/approve 的订单没有 prId，detailAfterSave 不会查 PR
    }

    private ScRfq rfq(Long id, Long prId) {
        ScRfq rfq = new ScRfq();
        rfq.setId(id);
        rfq.setPrId(prId);
        rfq.setStatus("CLOSED");
        return rfq;
    }

    private ScAward award(Long itemId, String supplierCode, String price) {
        ScAward award = new ScAward();
        award.setRfqId(201L);
        award.setItemId(itemId);
        award.setSupplierCode(supplierCode);
        award.setUnitPrice(new BigDecimal(price));
        return award;
    }

    private ScRfqLine rfqLine(Long itemId, String qty) {
        ScRfqLine line = new ScRfqLine();
        line.setItemId(itemId);
        line.setQty(new BigDecimal(qty));
        return line;
    }

    private PoOrder order(Long id, String no, String status) {
        PoOrder order = new PoOrder();
        order.setId(id);
        order.setNo(no);
        order.setSupplierCode("SUP0001");
        order.setStatus(status);
        order.setOrderDate(LocalDate.of(2026, 12, 8));
        order.setTotalAmount(BigDecimal.ZERO);
        order.setCurrency("CNY");
        order.setPaymentTerms(30);
        order.setSource("RFQ");
        return order;
    }

    private PoLine poLine(Long id, Long poId, String qty, String received) {
        PoLine line = new PoLine();
        line.setId(id);
        line.setPoId(poId);
        line.setLineNo(1);
        line.setItemId(1L);
        line.setItemCode("ITEM");
        line.setQty(new BigDecimal(qty));
        line.setUnitPrice(new BigDecimal("0.1"));
        line.setAmount(new BigDecimal("0.1"));
        line.setReceivedQty(new BigDecimal(received));
        return line;
    }

    private PrRequisition pr(Long id, String status, String total) {
        PrRequisition pr = new PrRequisition();
        pr.setId(id);
        pr.setNo("PR2026120001");
        pr.setStatus(status);
        pr.setTotalAmount(new BigDecimal(total));
        return pr;
    }

    private PrLine prLine(Integer lineNo, Long itemId, String itemCode, String qty, String estPrice) {
        PrLine line = new PrLine();
        line.setLineNo(lineNo);
        line.setItemId(itemId);
        line.setItemCode(itemCode);
        line.setQty(new BigDecimal(qty));
        line.setEstPrice(new BigDecimal(estPrice));
        return line;
    }

    private MdmItem item(Long id, String code, String name) {
        MdmItem item = new MdmItem();
        item.setId(id);
        item.setCode(code);
        item.setName(name);
        return item;
    }
}
