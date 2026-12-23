package com.procuremate.inbound.service;

import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.inbound.api.dto.ReceiptCreateRequest;
import com.procuremate.inbound.api.dto.ReceiptListItem;
import com.procuremate.inbound.api.dto.ReceiptPostView;
import com.procuremate.inbound.api.dto.ReceiptView;
import com.procuremate.inbound.domain.IbReceipt;
import com.procuremate.inbound.domain.IbReceiptLine;
import com.procuremate.inbound.domain.ReceiptStatus;
import com.procuremate.inbound.infra.IbReceiptLineRepository;
import com.procuremate.inbound.infra.IbReceiptRepository;
import com.procuremate.inbound.infra.StockStore;
import com.procuremate.mdm.api.dto.SupplierView;
import com.procuremate.mdm.domain.MdmItem;
import com.procuremate.mdm.infra.MdmItemRepository;
import com.procuremate.mdm.service.MdmService;
import com.procuremate.platform.seq.BizSeqGenerator;
import com.procuremate.po.domain.PoLine;
import com.procuremate.po.domain.PoOrder;
import com.procuremate.po.domain.PoStatus;
import com.procuremate.po.infra.PoLineRepository;
import com.procuremate.po.infra.PoOrderRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 收货服务单测：建草稿校验、过账四步（回写 PO、加库存、记流水、改状态）、幂等与竞态兜底。
 *
 * <p>SQL 约束（{@code ck_gr_line_qty}、{@code ck_po_line_recv}）与真实事务回滚由
 * {@code tools/verify-b5b.ps1} 覆盖。
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class InboundServiceTest {

    @Mock
    private IbReceiptRepository receiptRepository;
    @Mock
    private IbReceiptLineRepository lineRepository;
    @Mock
    private PoOrderRepository orderRepository;
    @Mock
    private PoLineRepository poLineRepository;
    @Mock
    private MdmItemRepository itemRepository;
    @Mock
    private MdmService mdmService;
    @Mock
    private StockStore stockStore;
    @Mock
    private BizSeqGenerator seqGenerator;

    @InjectMocks
    private InboundService inboundService;

    /** 过账走 {@code lockById} 做行锁；单测里把它路由到 {@code findById} 的桩，避免逐例重复桩。 */
    @org.junit.jupiter.api.BeforeEach
    void routeLockByIdToFindById() {
        lenient().when(receiptRepository.lockById(anyLong()))
                .thenAnswer(inv -> receiptRepository.findById(inv.getArgument(0)));
    }

    // ------------------------------------------------------------------ 建草稿

    @Test
    @DisplayName("建草稿：订单不存在 → 10004")
    void createOrderMissing() {
        when(orderRepository.findById(9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> inboundService.create(request(9L, line(1001L, "10", "10", "0"))))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    @DisplayName("建草稿：订单未审批（DRAFT）→ 60003 并带当前状态")
    void createOrderNotReceivable() {
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order(301L, PoStatus.DRAFT)));

        assertThatThrownBy(() -> inboundService.create(request(301L, line(1001L, "10", "10", "0"))))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    BizException err = (BizException) e;
                    assertThat(err.getErrorCode()).isEqualTo(ErrorCode.RECEIPT_STATUS_INVALID);
                    assertThat(((Map<?, ?>) err.getData()).get("currentStatus")).isEqualTo("DRAFT");
                });
    }

    @Test
    @DisplayName("建草稿：明细为空 → 60005")
    void createLinesEmpty() {
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order(301L, PoStatus.APPROVED)));

        assertThatThrownBy(() -> inboundService.create(new ReceiptCreateRequest(301L, "WH01", null, List.of())))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.RECEIPT_LINES_EMPTY);
    }

    @Test
    @DisplayName("建草稿：订单行不属于该订单 → 10001")
    void createLineNotBelongToOrder() {
        stubReceivableOrder();

        assertThatThrownBy(() -> inboundService.create(request(301L, line(9999L, "10", "10", "0"))))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.PARAM_INVALID);
    }

    @Test
    @DisplayName("建草稿：同一订单行重复出现 → 10001")
    void createLineDuplicated() {
        stubReceivableOrder();

        assertThatThrownBy(() -> inboundService.create(
                request(301L, line(1001L, "5", "5", "0"), line(1001L, "5", "5", "0"))))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.PARAM_INVALID);
    }

    @Test
    @DisplayName("建草稿：收货数为 0 → 10001")
    void createQtyNotPositive() {
        stubReceivableOrder();

        assertThatThrownBy(() -> inboundService.create(request(301L, line(1001L, "0", "0", "0"))))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.PARAM_INVALID);
    }

    @Test
    @DisplayName("建草稿：合格数 + 不合格数 ≠ 收货数 → 60004")
    void createQtyMismatch() {
        stubReceivableOrder();

        assertThatThrownBy(() -> inboundService.create(request(301L, line(1001L, "10", "8", "1"))))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.RECEIPT_QTY_MISMATCH);
    }

    @Test
    @DisplayName("建草稿：超过订单未收数量 → 60001，data.maxQty 是剩余可收量")
    void createExceedRemaining() {
        stubReceivableOrder(); // 行 1001：qty=100，已收 40 → 最多 60

        assertThatThrownBy(() -> inboundService.create(request(301L, line(1001L, "61", "61", "0"))))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    BizException err = (BizException) e;
                    assertThat(err.getErrorCode()).isEqualTo(ErrorCode.RECEIPT_QTY_EXCEED);
                    assertThat(((Map<?, ?>) err.getData()).get("maxQty")).isEqualTo("60.0000");
                });
    }

    @Test
    @DisplayName("建草稿成功：DRAFT、GR 单号、默认仓 WH01、行号从 1 递增，且不动库存")
    void createDraftOk() {
        stubReceivableOrder();
        when(seqGenerator.next("GR")).thenReturn("GR2026120001");
        when(receiptRepository.save(any(IbReceipt.class))).thenAnswer(inv -> {
            IbReceipt r = inv.getArgument(0);
            r.setId(401L);
            return r;
        });
        when(lineRepository.saveAll(anyList())).thenAnswer(inv -> {
            List<IbReceiptLine> lines = inv.getArgument(0);
            long id = 5000L;
            for (IbReceiptLine l : lines) {
                l.setId(++id);
            }
            return lines;
        });
        stubOrderLookup();

        ReceiptView view = inboundService.create(request(301L,
                line(1001L, "60", "58", "2"), line(1002L, "5", "5", "0")));

        assertThat(view.status()).isEqualTo(ReceiptStatus.DRAFT);
        assertThat(view.no()).isEqualTo("GR2026120001");
        assertThat(view.warehouseCode()).isEqualTo("WH01");
        assertThat(view.lines()).hasSize(2);
        assertThat(view.lines().get(0).lineNo()).isEqualTo(1);
        assertThat(view.lines().get(1).lineNo()).isEqualTo(2);
        assertThat(view.lines().get(0).qty()).isEqualByComparingTo("60.0000");
        assertThat(view.lines().get(0).rejectQty()).isEqualByComparingTo("2.0000");
        verifyNoInteractions(stockStore);
    }

    @Test
    @DisplayName("建草稿：显式仓库号被保留")
    void createKeepsWarehouse() {
        stubReceivableOrder();
        when(seqGenerator.next("GR")).thenReturn("GR2026120002");
        when(receiptRepository.save(any(IbReceipt.class))).thenAnswer(inv -> {
            IbReceipt r = inv.getArgument(0);
            r.setId(402L);
            return r;
        });
        when(lineRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        stubOrderLookup();

        ReceiptView view = inboundService.create(
                new ReceiptCreateRequest(301L, " WH02 ", "整单到货", List.of(line(1001L, "10", "10", "0"))));

        assertThat(view.warehouseCode()).isEqualTo("WH02");
        assertThat(view.remark()).isEqualTo("整单到货");
    }

    // ------------------------------------------------------------------ 详情

    @Test
    @DisplayName("详情：不存在 → 10004")
    void detailMissing() {
        when(receiptRepository.findById(9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> inboundService.detail(9L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    @DisplayName("详情：带回 PO 号、供应商名、物料名与订单行号")
    void detailAssembles() {
        IbReceipt receipt = receipt(401L, "GR2026120001", ReceiptStatus.POSTED, 301L);
        when(receiptRepository.findById(401L)).thenReturn(Optional.of(receipt));
        when(lineRepository.findByReceiptIdOrderByLineNoAsc(401L)).thenReturn(List.of(rline(5001L, 1, 1001L, 1L, "60", "58", "2")));
        stubOrderLookup();
        when(mdmService.supplier("SUP0001")).thenReturn(
                new SupplierView(1L, "SUP0001", "华强电子", null, null, 30, 7, new BigDecimal("4.5"), true, List.of()));
        when(itemRepository.findAllById(anyList())).thenReturn(List.of(item(1L, "CAP-0402", "贴片电容")));

        ReceiptView view = inboundService.detail(401L);

        assertThat(view.poNo()).isEqualTo("PO2026120001");
        assertThat(view.supplierName()).isEqualTo("华强电子");
        assertThat(view.lines()).singleElement().satisfies(l -> {
            assertThat(l.poLineNo()).isEqualTo(1);
            assertThat(l.itemCode()).isEqualTo("ITEM-1");
            assertThat(l.itemName()).isEqualTo("贴片电容");
            assertThat(l.qualifiedQty()).isEqualByComparingTo("58.0000");
        });
    }

    // ------------------------------------------------------------------ 过账

    @Test
    @DisplayName("过账：已过账的单据再提交 → 60003")
    void postAlreadyPosted() {
        when(receiptRepository.findById(401L)).thenReturn(
                Optional.of(receipt(401L, "GR2026120001", ReceiptStatus.POSTED, 301L)));

        assertThatThrownBy(() -> inboundService.post(401L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.RECEIPT_STATUS_INVALID);
    }

    @Test
    @DisplayName("过账：草稿但明细为空 → 60005")
    void postLinesEmpty() {
        when(receiptRepository.findById(401L)).thenReturn(Optional.of(receipt(401L, "GR2026120001", ReceiptStatus.DRAFT, 301L)));
        when(lineRepository.findByReceiptIdOrderByLineNoAsc(401L)).thenReturn(List.of());

        assertThatThrownBy(() -> inboundService.post(401L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.RECEIPT_LINES_EMPTY);
    }

    @Test
    @DisplayName("过账（部分收货）：回写已收 58、入库 58、记 1 条流水、PO → PARTIAL_RECEIVED")
    void postPartial() {
        IbReceipt receipt = receipt(401L, "GR2026120001", ReceiptStatus.DRAFT, 301L);
        when(receiptRepository.findById(401L)).thenReturn(Optional.of(receipt));
        when(lineRepository.findByReceiptIdOrderByLineNoAsc(401L))
                .thenReturn(List.of(rline(5001L, 1, 1001L, 1L, "60", "58", "2")));
        PoOrder order = order(301L, PoStatus.APPROVED);
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order));
        // 第一次查（过账前）、第二次查（重算状态）
        PoLine line = poLine(1001L, 301L, 1, 1L, "200", "40");
        when(poLineRepository.findByPoIdOrderByLineNoAsc(301L)).thenReturn(List.of(line));
        when(poLineRepository.save(any(PoLine.class))).thenAnswer(inv -> inv.getArgument(0));
        when(receiptRepository.save(any(IbReceipt.class))).thenAnswer(inv -> inv.getArgument(0));

        ReceiptPostView posted = inboundService.post(401L);

        assertThat(posted.status()).isEqualTo(ReceiptStatus.POSTED);
        assertThat(posted.postedAt()).isNotNull();
        assertThat(line.getReceivedQty()).isEqualByComparingTo("98.0000");
        verify(stockStore).addOnHand(1L, "WH01", new BigDecimal("58.0000"));
        verify(stockStore, times(1)).insertMove(eq(1L), eq("WH01"), eq("GR"), eq(new BigDecimal("58.0000")),
                eq("RECEIPT"), eq(401L), anyString());
        assertThat(order.getStatus()).isEqualTo(PoStatus.PARTIAL_RECEIVED);
    }

    @Test
    @DisplayName("过账（全部收满）：PO → RECEIVED")
    void postAllReceived() {
        IbReceipt receipt = receipt(401L, "GR2026120001", ReceiptStatus.DRAFT, 301L);
        when(receiptRepository.findById(401L)).thenReturn(Optional.of(receipt));
        when(lineRepository.findByReceiptIdOrderByLineNoAsc(401L))
                .thenReturn(List.of(rline(5001L, 1, 1001L, 1L, "60", "60", "0")));
        PoOrder order = order(301L, PoStatus.PARTIAL_RECEIVED);
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order));
        PoLine line = poLine(1001L, 301L, 1, 1L, "100", "40");
        when(poLineRepository.findByPoIdOrderByLineNoAsc(301L)).thenReturn(List.of(line));
        when(poLineRepository.save(any(PoLine.class))).thenAnswer(inv -> inv.getArgument(0));
        when(receiptRepository.save(any(IbReceipt.class))).thenAnswer(inv -> inv.getArgument(0));

        inboundService.post(401L);

        assertThat(line.getReceivedQty()).isEqualByComparingTo("100.0000");
        assertThat(order.getStatus()).isEqualTo(PoStatus.RECEIVED);
    }

    @Test
    @DisplayName("过账：合格数为 0 的全检不合格单入库为 0，不写流水，PO 状态不变")
    void postZeroQualified() {
        IbReceipt receipt = receipt(401L, "GR2026120001", ReceiptStatus.DRAFT, 301L);
        when(receiptRepository.findById(401L)).thenReturn(Optional.of(receipt));
        when(lineRepository.findByReceiptIdOrderByLineNoAsc(401L))
                .thenReturn(List.of(rline(5001L, 1, 1001L, 1L, "20", "0", "20")));
        PoOrder order = order(301L, PoStatus.APPROVED);
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order));
        PoLine line = poLine(1001L, 301L, 1, 1L, "100", "0");
        when(poLineRepository.findByPoIdOrderByLineNoAsc(301L)).thenReturn(List.of(line));
        when(poLineRepository.save(any(PoLine.class))).thenAnswer(inv -> inv.getArgument(0));
        when(receiptRepository.save(any(IbReceipt.class))).thenAnswer(inv -> inv.getArgument(0));

        inboundService.post(401L);

        verify(stockStore, never()).addOnHand(anyLong(), anyString(), any());
        verify(stockStore, never()).insertMove(anyLong(), anyString(), anyString(), any(), anyString(), any(), anyString());
        assertThat(line.getReceivedQty()).isEqualByComparingTo("0.0000");
        assertThat(order.getStatus()).isEqualTo(PoStatus.APPROVED);
    }

    @Test
    @DisplayName("过账：草稿停放期间余量被吃掉 → 60001（不靠数据库 check 兜底）")
    void postExceedRemainingDetectedOnPost() {
        IbReceipt receipt = receipt(401L, "GR2026120001", ReceiptStatus.DRAFT, 301L);
        when(receiptRepository.findById(401L)).thenReturn(Optional.of(receipt));
        when(lineRepository.findByReceiptIdOrderByLineNoAsc(401L))
                .thenReturn(List.of(rline(5001L, 1, 1001L, 1L, "80", "80", "0")));
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order(301L, PoStatus.APPROVED)));
        // 已收 40，只剩 60，草稿却要收 80
        when(poLineRepository.findByPoIdOrderByLineNoAsc(301L))
                .thenReturn(List.of(poLine(1001L, 301L, 1, 1L, "100", "40")));

        assertThatThrownBy(() -> inboundService.post(401L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.RECEIPT_QTY_EXCEED);
        verifyNoInteractions(stockStore);
    }

    @Test
    @DisplayName("过账：收货行的订单行已被物理删除 → 10004")
    void postPoLineMissing() {
        IbReceipt receipt = receipt(401L, "GR2026120001", ReceiptStatus.DRAFT, 301L);
        when(receiptRepository.findById(401L)).thenReturn(Optional.of(receipt));
        when(lineRepository.findByReceiptIdOrderByLineNoAsc(401L))
                .thenReturn(List.of(rline(5001L, 1, 1001L, 1L, "10", "10", "0")));
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order(301L, PoStatus.APPROVED)));
        when(poLineRepository.findByPoIdOrderByLineNoAsc(301L)).thenReturn(List.of());

        assertThatThrownBy(() -> inboundService.post(401L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    // ------------------------------------------------------------------ 夹具

    // ------------------------------------------------------------------ 列表

    @Test
    @DisplayName("列表：空页直接返回，不查订单 / 明细 / 供应商")
    void listEmptyPageSkipsLookups() {
        when(receiptRepository.search(isNull(), isNull(), isNull(), isNull(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 10), 0));

        PageResult<ReceiptListItem> result = inboundService.list(null, null, null, null, PageQuery.of(1, 10));

        assertThat(result.items()).isEmpty();
        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(1);
        verifyNoInteractions(orderRepository, lineRepository, mdmService);
    }

    @Test
    @DisplayName("列表：组装订单号 / 供应商名 / 明细行数，同供应商只查一次")
    void listBuildsItemsWithPoSupplierAndLineCount() {
        IbReceipt draft = receipt(401L, "GR2026120001", ReceiptStatus.DRAFT, 301L);
        draft.setCreatedBy("wh01");
        IbReceipt posted = receipt(402L, "GR2026120002", ReceiptStatus.POSTED, 302L);
        posted.setCreatedBy("wh01");
        when(receiptRepository.search(isNull(), isNull(), isNull(), isNull(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(draft, posted), PageRequest.of(0, 10), 2));
        PoOrder order302 = order(302L, PoStatus.APPROVED);
        when(orderRepository.findAllById(List.of(301L, 302L))).thenReturn(List.of(order(301L, PoStatus.APPROVED), order302));
        when(lineRepository.findByReceiptIdInOrderByReceiptIdAscLineNoAsc(List.of(401L, 402L))).thenReturn(List.of(
                rline(5001L, 1, 1001L, 1L, "10", "10", "0"),
                rline(5002L, 2, 1002L, 2L, "5", "5", "0"),
                rlineForReceipt(5003L, 402L, 1, 1001L, 1L, "60", "58", "2")));
        when(mdmService.supplier("SUP0001")).thenReturn(
                new SupplierView(1L, "SUP0001", "华强电子", null, null, 30, 7, new BigDecimal("4.5"), true, List.of()));

        PageResult<ReceiptListItem> result = inboundService.list(null, null, null, null, PageQuery.of(1, 10));

        assertThat(result.total()).isEqualTo(2);
        assertThat(result.items()).hasSize(2);
        ReceiptListItem first = result.items().get(0);
        assertThat(first.no()).isEqualTo("GR2026120001");
        assertThat(first.status()).isEqualTo(ReceiptStatus.DRAFT);
        assertThat(first.poNo()).isEqualTo("PO2026120001");
        assertThat(first.supplierName()).isEqualTo("华强电子");
        assertThat(first.lineCount()).isEqualTo(2);
        assertThat(first.createdBy()).isEqualTo("wh01");
        ReceiptListItem second = result.items().get(1);
        assertThat(second.no()).isEqualTo("GR2026120002");
        assertThat(second.lineCount()).isEqualTo(1);
        verify(mdmService, times(1)).supplier("SUP0001");
    }

    @Test
    @DisplayName("列表：状态大写、关键字包 % 小写、页码偏移与筛选透传")
    void listNormalizesFiltersAndPaging() {
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        when(receiptRepository.search(eq("POSTED"), eq(301L), eq("WH01"), eq("%gr2026%"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 5), 7));

        PageResult<ReceiptListItem> result = inboundService.list(" posted ", 301L, " WH01 ", " GR2026 ",
                PageQuery.of(2, 5));

        verify(receiptRepository).search(eq("POSTED"), eq(301L), eq("WH01"), eq("%gr2026%"), pageable.capture());
        assertThat(pageable.getValue().getPageNumber()).isEqualTo(1);
        assertThat(pageable.getValue().getPageSize()).isEqualTo(5);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.size()).isEqualTo(5);
        assertThat(result.total()).isEqualTo(7);
    }

    private void stubReceivableOrder() {
        when(orderRepository.findById(301L)).thenReturn(Optional.of(order(301L, PoStatus.APPROVED)));
        when(poLineRepository.findByPoIdOrderByLineNoAsc(301L)).thenReturn(List.of(
                poLine(1001L, 301L, 1, 1L, "100", "40"),
                poLine(1002L, 301L, 2, 2L, "50", "0")));
    }

    /** 保存 / 详情路径还会再查一次订单与订单行，桩放宽（lenient）避免 UnnecessaryStubbing。 */
    private void stubOrderLookup() {
        lenient().when(orderRepository.findById(301L)).thenReturn(Optional.of(order(301L, PoStatus.APPROVED)));
        lenient().when(poLineRepository.findByPoIdOrderByLineNoAsc(301L)).thenReturn(List.of(
                poLine(1001L, 301L, 1, 1L, "100", "40"),
                poLine(1002L, 301L, 2, 2L, "50", "0")));
        lenient().when(itemRepository.findAllById(anyList())).thenReturn(List.of(
                item(1L, "CAP-0402", "贴片电容"), item(2L, "RES-0603", "贴片电阻")));
        lenient().when(mdmService.supplier("SUP0001")).thenReturn(
                new SupplierView(1L, "SUP0001", "华强电子", null, null, 30, 7, new BigDecimal("4.5"), true, List.of()));
    }

    private ReceiptCreateRequest request(Long poId, ReceiptCreateRequest.ReceiptLineRequest... lines) {
        return new ReceiptCreateRequest(poId, null, null, List.of(lines));
    }

    private ReceiptCreateRequest.ReceiptLineRequest line(Long poLineId, String qty, String qualified, String reject) {
        return new ReceiptCreateRequest.ReceiptLineRequest(poLineId, qty, qualified, reject);
    }

    private PoOrder order(Long id, String status) {
        PoOrder order = new PoOrder();
        order.setId(id);
        order.setNo("PO2026120001");
        order.setSupplierCode("SUP0001");
        order.setStatus(status);
        return order;
    }

    private PoLine poLine(Long id, Long poId, int lineNo, Long itemId, String qty, String received) {
        PoLine line = new PoLine();
        line.setId(id);
        line.setPoId(poId);
        line.setLineNo(lineNo);
        line.setItemId(itemId);
        line.setItemCode("ITEM-" + itemId);
        line.setQty(new BigDecimal(qty));
        line.setUnitPrice(new BigDecimal("0.1"));
        line.setAmount(new BigDecimal("0.1"));
        line.setReceivedQty(new BigDecimal(received));
        return line;
    }

    private IbReceipt receipt(Long id, String no, String status, Long poId) {
        IbReceipt receipt = new IbReceipt();
        receipt.setId(id);
        receipt.setNo(no);
        receipt.setPoId(poId);
        receipt.setWarehouseCode("WH01");
        receipt.setStatus(status);
        return receipt;
    }

    private IbReceiptLine rline(Long id, int lineNo, Long poLineId, Long itemId,
                                String qty, String qualified, String reject) {
        IbReceiptLine line = new IbReceiptLine();
        line.setId(id);
        line.setReceiptId(401L);
        line.setLineNo(lineNo);
        line.setPoLineId(poLineId);
        line.setItemId(itemId);
        line.setQty(new BigDecimal(qty));
        line.setQualifiedQty(new BigDecimal(qualified));
        line.setRejectQty(new BigDecimal(reject));
        return line;
    }

    private IbReceiptLine rlineForReceipt(Long id, Long receiptId, int lineNo, Long poLineId, Long itemId,
                                          String qty, String qualified, String reject) {
        IbReceiptLine line = rline(id, lineNo, poLineId, itemId, qty, qualified, reject);
        line.setReceiptId(receiptId);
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
