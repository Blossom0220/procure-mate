package com.procuremate.inbound.service;

import com.procuremate.common.api.Money;
import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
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
import com.procuremate.mdm.domain.MdmItem;
import com.procuremate.mdm.infra.MdmItemRepository;
import com.procuremate.mdm.service.MdmService;
import com.procuremate.platform.seq.BizSeqGenerator;
import com.procuremate.po.domain.PoLine;
import com.procuremate.po.domain.PoOrder;
import com.procuremate.po.domain.PoStatus;
import com.procuremate.po.infra.PoLineRepository;
import com.procuremate.po.infra.PoOrderRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 收货（docs/03 3.8、docs/05 5.3）。
 *
 * <p>两段式：<b>建草稿</b>只落单据、不动库存；<b>过账</b>才回写 PO 已收数量、加库存、记流水。
 * 分开是为了让"货到了先登记、检验完再过账"的现场流程有地方暂存。
 *
 * <p>刻意的取舍：
 * <ul>
 *   <li>只有<b>合格数</b>入库，不合格数只记在收货行上，不进库存（不合格品的处置属来料检验流程，本期不做）；</li>
 *   <li>建单和过账各校验一次"未收数量"：草稿可能放很久才过账，期间别的收货单可能已经吃掉余量；</li>
 *   <li>合格数为 0 的行不写库存流水——零数量流水没有审计价值，还会让重建出来的余额多出空行。</li>
 * </ul>
 */
@Service
public class InboundService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String DEFAULT_WAREHOUSE = "WH01";
    private static final String BIZ_GR = "GR";
    private static final String REF_RECEIPT = "RECEIPT";

    private final IbReceiptRepository receiptRepository;
    private final IbReceiptLineRepository lineRepository;
    private final PoOrderRepository orderRepository;
    private final PoLineRepository poLineRepository;
    private final MdmItemRepository itemRepository;
    private final MdmService mdmService;
    private final StockStore stockStore;
    private final BizSeqGenerator seqGenerator;

    public InboundService(IbReceiptRepository receiptRepository,
                          IbReceiptLineRepository lineRepository,
                          PoOrderRepository orderRepository,
                          PoLineRepository poLineRepository,
                          MdmItemRepository itemRepository,
                          MdmService mdmService,
                          StockStore stockStore,
                          BizSeqGenerator seqGenerator) {
        this.receiptRepository = receiptRepository;
        this.lineRepository = lineRepository;
        this.orderRepository = orderRepository;
        this.poLineRepository = poLineRepository;
        this.itemRepository = itemRepository;
        this.mdmService = mdmService;
        this.stockStore = stockStore;
        this.seqGenerator = seqGenerator;
    }

    // ------------------------------------------------------------------ 建草稿

    @Transactional
    public ReceiptView create(ReceiptCreateRequest request) {
        PoOrder order = orderRepository.findById(request.poId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "采购订单不存在：" + request.poId()));
        if (!PoStatus.APPROVED.equals(order.getStatus()) && !PoStatus.PARTIAL_RECEIVED.equals(order.getStatus())) {
            throw new BizException(ErrorCode.RECEIPT_STATUS_INVALID,
                    "只有已审批或部分收货的订单可以收货，当前状态：" + order.getStatus(),
                    Map.of("currentStatus", order.getStatus()));
        }
        if (request.lines() == null || request.lines().isEmpty()) {
            throw new BizException(ErrorCode.RECEIPT_LINES_EMPTY, "收货单明细不能为空", null);
        }
        Map<Long, PoLine> poLines = poLineRepository.findByPoIdOrderByLineNoAsc(order.getId()).stream()
                .collect(Collectors.toMap(PoLine::getId, Function.identity(), (a, b) -> a));

        Set<Long> seen = new HashSet<>();
        List<IbReceiptLine> drafts = new ArrayList<>();
        int lineNo = 1;
        for (ReceiptCreateRequest.ReceiptLineRequest line : request.lines()) {
            PoLine poLine = poLines.get(line.poLineId());
            if (poLine == null) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "收货行不属于该订单：poLineId=" + line.poLineId(), null);
            }
            if (!seen.add(line.poLineId())) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "同一订单行不能重复收货：poLineId=" + line.poLineId(), null);
            }
            BigDecimal qty = Money.of(line.qty());
            BigDecimal qualified = Money.of(line.qualifiedQty());
            BigDecimal reject = Money.of(line.rejectQty());
            if (!Money.isPositive(qty)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "收货数量必须大于 0", null);
            }
            if (!Money.isNonNegative(qualified) || !Money.isNonNegative(reject)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "合格数与不合格数不能为负", null);
            }
            if (qualified.add(reject).compareTo(qty) != 0) {
                throw new BizException(ErrorCode.RECEIPT_QTY_MISMATCH,
                        "合格数 + 不合格数必须等于收货数：qty=" + qty.toPlainString(), null);
            }
            BigDecimal remaining = Money.of(poLine.getQty()).subtract(Money.of(poLine.getReceivedQty()));
            if (qty.compareTo(remaining) > 0) {
                throw new BizException(ErrorCode.RECEIPT_QTY_EXCEED,
                        "收货数量超过订单未收数量，本行最多可收 " + remaining.toPlainString(),
                        Map.of("maxQty", Money.of(remaining).toPlainString(), "poLineId", poLine.getId()));
            }

            IbReceiptLine draft = new IbReceiptLine();
            draft.setLineNo(lineNo++);
            draft.setPoLineId(poLine.getId());
            draft.setItemId(poLine.getItemId());
            draft.setQty(qty);
            draft.setQualifiedQty(qualified);
            draft.setRejectQty(reject);
            drafts.add(draft);
        }

        IbReceipt receipt = new IbReceipt();
        receipt.setNo(seqGenerator.next("GR"));
        receipt.setPoId(order.getId());
        receipt.setWarehouseCode(normalizeWarehouse(request.warehouseCode()));
        receipt.setStatus(ReceiptStatus.DRAFT);
        receipt.setRemark(request.remark() == null ? null : truncate(request.remark().strip(), 500));
        IbReceipt saved = receiptRepository.save(receipt);
        drafts.forEach(line -> line.setReceiptId(saved.getId()));
        List<IbReceiptLine> lines = lineRepository.saveAll(drafts);
        return toView(saved, lines);
    }

    // ------------------------------------------------------------------ 详情

    /**
     * 收货单列表（配套前端：docs/DECISIONS.md 2026-12-22 条目）。
     *
     * <p>一次批量取订单与明细行数，避免列表变成 N+1；供应商名逐家查询但按编码去重。
     */
    @Transactional(readOnly = true)
    public PageResult<ReceiptListItem> list(String status, Long poId, String warehouseCode, String keyword,
                                             PageQuery query) {
        String normalizedStatus = blankToNull(status);
        if (normalizedStatus != null) {
            normalizedStatus = normalizedStatus.toUpperCase();
        }
        String normalizedKeyword = blankToNull(keyword);
        if (normalizedKeyword != null) {
            normalizedKeyword = "%" + normalizedKeyword.toLowerCase() + "%";
        }
        Page<IbReceipt> page = receiptRepository.search(normalizedStatus, poId, blankToNull(warehouseCode),
                normalizedKeyword, PageRequest.of(query.page() - 1, query.size()));
        List<IbReceipt> receipts = page.getContent();
        if (receipts.isEmpty()) {
            return PageResult.of(List.of(), page.getTotalElements(), query.page(), query.size());
        }

        List<Long> poIds = receipts.stream().map(IbReceipt::getPoId).filter(Objects::nonNull).distinct().toList();
        Map<Long, PoOrder> orders = orderRepository.findAllById(poIds).stream()
                .collect(Collectors.toMap(PoOrder::getId, Function.identity(), (a, b) -> a));

        Map<Long, Long> lineCounts = lineRepository
                .findByReceiptIdInOrderByReceiptIdAscLineNoAsc(receipts.stream().map(IbReceipt::getId).toList())
                .stream()
                .collect(Collectors.groupingBy(IbReceiptLine::getReceiptId, Collectors.counting()));

        Map<String, String> supplierNames = new LinkedHashMap<>();
        List<ReceiptListItem> items = new ArrayList<>();
        for (IbReceipt receipt : receipts) {
            PoOrder order = orders.get(receipt.getPoId());
            String supplierCode = order == null ? null : order.getSupplierCode();
            String supplierName = null;
            if (supplierCode != null) {
                supplierName = supplierNames.computeIfAbsent(supplierCode, code -> {
                    try {
                        return mdmService.supplier(code).name();
                    } catch (RuntimeException ignored) {
                        return null;
                    }
                });
            }
            items.add(new ReceiptListItem(
                    receipt.getId(),
                    receipt.getNo(),
                    receipt.getPoId(),
                    order == null ? null : order.getNo(),
                    supplierCode,
                    supplierName,
                    receipt.getWarehouseCode(),
                    receipt.getStatus(),
                    receipt.getReceivedAt(),
                    receipt.getRemark(),
                    lineCounts.getOrDefault(receipt.getId(), 0L),
                    receipt.getCreatedBy(),
                    receipt.getCreatedAt()));
        }
        return PageResult.of(items, page.getTotalElements(), query.page(), query.size());
    }

    @Transactional(readOnly = true)
    public ReceiptView detail(Long id) {
        IbReceipt receipt = requireReceipt(id);
        return toView(receipt, lineRepository.findByReceiptIdOrderByLineNoAsc(id));
    }

    // ------------------------------------------------------------------ 过账

    @Transactional
    public ReceiptPostView post(Long id) {
        // 独占锁：同一张单的并发过账串行化，第二笔进来必然读到 POSTED。
        IbReceipt receipt = receiptRepository.lockById(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "收货单不存在：" + id));
        if (!ReceiptStatus.isDraft(receipt.getStatus())) {
            throw new BizException(ErrorCode.RECEIPT_STATUS_INVALID,
                    "只有草稿状态的收货单可以过账，当前状态：" + receipt.getStatus(),
                    Map.of("currentStatus", receipt.getStatus()));
        }
        List<IbReceiptLine> lines = lineRepository.findByReceiptIdOrderByLineNoAsc(id);
        if (lines.isEmpty()) {
            throw new BizException(ErrorCode.RECEIPT_LINES_EMPTY, "收货单明细不能为空", null);
        }
        PoOrder order = orderRepository.findById(receipt.getPoId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "采购订单不存在：" + receipt.getPoId()));
        Map<Long, PoLine> poLines = poLineRepository.findByPoIdOrderByLineNoAsc(order.getId()).stream()
                .collect(Collectors.toMap(PoLine::getId, Function.identity(), (a, b) -> a));

        String operator = com.procuremate.common.security.CurrentUser.username();
        for (IbReceiptLine line : lines) {
            PoLine poLine = poLines.get(line.getPoLineId());
            if (poLine == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "订单行不存在：" + line.getPoLineId(), null);
            }
            BigDecimal qualified = Money.of(line.getQualifiedQty());
            BigDecimal received = Money.of(poLine.getReceivedQty());
            BigDecimal nextReceived = Money.sum(received, qualified);
            if (nextReceived.compareTo(Money.of(poLine.getQty())) > 0) {
                throw new BizException(ErrorCode.RECEIPT_QTY_EXCEED,
                        "收货数量超过订单未收数量，行号 " + poLine.getLineNo(),
                        Map.of("maxQty", Money.of(poLine.getQty()).subtract(received).toPlainString(),
                                "poLineId", poLine.getId()));
            }
            poLine.setReceivedQty(nextReceived);
            poLineRepository.save(poLine);
            if (qualified.signum() > 0) {
                stockStore.addOnHand(poLine.getItemId(), receipt.getWarehouseCode(), qualified);
                stockStore.insertMove(poLine.getItemId(), receipt.getWarehouseCode(), BIZ_GR, qualified,
                        REF_RECEIPT, receipt.getId(), operator == null ? "system" : operator);
            }
        }

        LocalDateTime now = LocalDateTime.now(ZONE);
        receipt.setStatus(ReceiptStatus.POSTED);
        receipt.setReceivedAt(now);
        receiptRepository.save(receipt);

        refreshOrderStatus(order);
        return new ReceiptPostView(receipt.getId(), receipt.getNo(), receipt.getStatus(), now);
    }

    // ------------------------------------------------------------------ 内部

    /** 全部行收满 → RECEIVED；收了一部分 → PARTIAL_RECEIVED；一行未收保持 APPROVED。 */
    private void refreshOrderStatus(PoOrder order) {
        List<PoLine> lines = poLineRepository.findByPoIdOrderByLineNoAsc(order.getId());
        boolean allReceived = !lines.isEmpty() && lines.stream()
                .allMatch(l -> Money.of(l.getReceivedQty()).compareTo(Money.of(l.getQty())) >= 0);
        boolean anyReceived = lines.stream().anyMatch(l -> Money.of(l.getReceivedQty()).signum() > 0);
        String next = allReceived ? PoStatus.RECEIVED : anyReceived ? PoStatus.PARTIAL_RECEIVED : PoStatus.APPROVED;
        if (!next.equals(order.getStatus())) {
            order.setStatus(next);
            orderRepository.save(order);
        }
    }

    private IbReceipt requireReceipt(Long id) {
        return receiptRepository.findById(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "收货单不存在：" + id));
    }

    private ReceiptView toView(IbReceipt receipt, List<IbReceiptLine> lines) {
        PoOrder order = orderRepository.findById(receipt.getPoId()).orElse(null);
        Map<Long, PoLine> poLines = order == null ? Map.of()
                : poLineRepository.findByPoIdOrderByLineNoAsc(order.getId()).stream()
                .collect(Collectors.toMap(PoLine::getId, Function.identity(), (a, b) -> a));
        Map<Long, MdmItem> items = new HashMap<>();
        itemRepository.findAllById(lines.stream().map(IbReceiptLine::getItemId).distinct().toList())
                .forEach(item -> items.put(item.getId(), item));

        List<ReceiptView.ReceiptLineView> lineViews = new ArrayList<>();
        for (IbReceiptLine line : lines) {
            PoLine poLine = poLines.get(line.getPoLineId());
            MdmItem item = items.get(line.getItemId());
            lineViews.add(new ReceiptView.ReceiptLineView(
                    line.getId(),
                    line.getLineNo(),
                    line.getPoLineId(),
                    poLine == null ? null : poLine.getLineNo(),
                    line.getItemId(),
                    poLine == null ? null : poLine.getItemCode(),
                    item == null ? null : item.getName(),
                    Money.of(line.getQty()),
                    Money.of(line.getQualifiedQty()),
                    Money.of(line.getRejectQty())));
        }
        String supplierName = null;
        if (order != null) {
            try {
                supplierName = mdmService.supplier(order.getSupplierCode()).name();
            } catch (RuntimeException ignored) {
                supplierName = null;
            }
        }
        return new ReceiptView(receipt.getId(), receipt.getNo(), receipt.getPoId(),
                order == null ? null : order.getNo(),
                order == null ? null : order.getSupplierCode(),
                supplierName,
                receipt.getWarehouseCode(), receipt.getStatus(), receipt.getReceivedAt(), receipt.getRemark(),
                lineViews, receipt.getCreatedBy(), receipt.getCreatedAt(), receipt.getVersion());
    }

    private static String normalizeWarehouse(String warehouseCode) {
        return warehouseCode == null || warehouseCode.isBlank() ? DEFAULT_WAREHOUSE : warehouseCode.strip();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
