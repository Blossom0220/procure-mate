package com.procuremate.po.service;

import com.procuremate.common.api.Money;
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
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 采购订单（docs/03 3.7、docs/05 5.3）。
 *
 * <p>两个来源、一条主线的写法：
 * <ul>
 *   <li><b>由 RFQ 下单</b>：读 {@code sc_award}，只取<b>本供应商</b>中标的那些物料行，
 *       单价取定标价，数量取询价行数量；该供应商没有任何定标行 → {@code 50003}。
 *       一个 RFQ 定标给 N 家供应商就生成 N 张 PO（docs/07 边界 16），不是一张。</li>
 *   <li><b>由 PR 直接下单</b>：单价取 {@code pr_line.est_price}，下单后 PR 推进到 {@code ORDERED}。</li>
 * </ul>
 *
 * <p>刻意的取舍：
 * <ul>
 *   <li>同一来源 + 同一供应商已有未取消订单时拒绝重复下单——数据库没有唯一键兜底，
 *       状态机之外再加一道业务校验，避免定标价被重复执行；</li>
 *   <li>{@code total_amount} 是 {@code not null} 列，必须在第一次 insert 前算好（PR 模块踩过）；</li>
 *   <li>与 PR 预估金额差异超 20% 只写 {@code po_change_log}，不回滚（docs/07 边界 18）。</li>
 * </ul>
 */
@Service
public class PoService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal PRICE_ALERT_RATIO = new BigDecimal("0.20");
    private static final String CURRENCY = "CNY";

    private final PoOrderRepository orderRepository;
    private final PoLineRepository lineRepository;
    private final PoChangeLogStore changeLogStore;
    private final ScRfqRepository rfqRepository;
    private final ScRfqLineRepository rfqLineRepository;
    private final ScAwardRepository awardRepository;
    private final PrService prService;
    private final PrRequisitionRepository prRequisitionRepository;
    private final MdmService mdmService;
    private final MdmItemRepository itemRepository;
    private final BizSeqGenerator seqGenerator;

    public PoService(PoOrderRepository orderRepository,
                     PoLineRepository lineRepository,
                     PoChangeLogStore changeLogStore,
                     ScRfqRepository rfqRepository,
                     ScRfqLineRepository rfqLineRepository,
                     ScAwardRepository awardRepository,
                     PrService prService,
                     PrRequisitionRepository prRequisitionRepository,
                     MdmService mdmService,
                     MdmItemRepository itemRepository,
                     BizSeqGenerator seqGenerator) {
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.changeLogStore = changeLogStore;
        this.rfqRepository = rfqRepository;
        this.rfqLineRepository = rfqLineRepository;
        this.awardRepository = awardRepository;
        this.prService = prService;
        this.prRequisitionRepository = prRequisitionRepository;
        this.mdmService = mdmService;
        this.itemRepository = itemRepository;
        this.seqGenerator = seqGenerator;
    }

    // ------------------------------------------------------------------ 查询

    public PageResult<PoView> list(String status, String supplierCode, LocalDate from, LocalDate to,
                                   PageQuery pageQuery) {
        Page<PoOrder> page = orderRepository.findAll(
                filter(status, supplierCode, from, to),
                PageRequest.of(pageQuery.page() - 1, pageQuery.size(),
                        Sort.by("createdAt").descending().and(Sort.by("id").descending())));

        List<PoOrder> content = page.getContent();
        if (content.isEmpty()) {
            return PageResult.of(List.of(), page.getTotalElements(), pageQuery.page(), pageQuery.size());
        }
        Map<Long, List<PoLine>> linesByPo = linesOf(content.stream().map(PoOrder::getId).toList());
        Map<Long, String> prNos = prNosOf(content);
        Map<String, String> supplierNames = supplierNames(content);
        List<PoView> views = content.stream()
                .map(o -> toView(o, linesByPo.getOrDefault(o.getId(), List.of()),
                        prNos.get(o.getPrId()), supplierNames.get(o.getSupplierCode()), Map.of()))
                .toList();
        return PageResult.of(views, page.getTotalElements(), pageQuery.page(), pageQuery.size());
    }

    public PoView detail(Long id) {
        PoOrder order = requireOrder(id);
        List<PoLine> lines = lineRepository.findByPoIdOrderByLineNoAsc(id);
        Map<Long, String> itemNames = itemNames(lines);
        String prNo = order.getPrId() == null ? null : prRequisitionRepository.findById(order.getPrId())
                .map(PrRequisition::getNo).orElse(null);
        return toView(order, lines, prNo, supplierName(order.getSupplierCode()), itemNames);
    }

    // ------------------------------------------------------------------ 建单

    @Transactional
    public PoView create(PoCreateRequest request) {
        boolean hasRfq = request.rfqId() != null;
        boolean hasPr = request.prId() != null;
        if (hasRfq == hasPr) {
            throw new BizException(ErrorCode.PARAM_INVALID, "rfqId 与 prId 必须且只能提供一个", null);
        }
        String supplierCode = request.supplierCode() == null ? "" : request.supplierCode().strip();
        SupplierView supplier = mdmService.supplier(supplierCode);
        if (!Boolean.TRUE.equals(supplier.enabled())) {
            throw new BizException(ErrorCode.SUPPLIER_DISABLED, "供应商已停用：" + supplierCode,
                    Map.of("supplierCode", supplierCode));
        }

        Long prId;
        Long rfqId = null;
        String source;
        List<LineDraft> drafts;
        LocalDate expectDate = null;
        if (hasRfq) {
            ScRfq rfq = rfqRepository.findById(request.rfqId())
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "询价单不存在：" + request.rfqId()));
            rfqId = rfq.getId();
            prId = rfq.getPrId();
            requireNotDuplicated(rfqId, prId, supplierCode);
            drafts = draftFromRfq(rfq, supplierCode);
            source = "RFQ";
        } else {
            // 先查重复：PR 被上一张订单翻成 ORDERED 后，直接报"已有订单号"比报"状态不可下单"更有用
            requireNotDuplicated(null, request.prId(), supplierCode);
            PrService.Snapshot snapshot = prService.snapshot(request.prId());
            PrRequisition pr = snapshot.requisition();
            if (!PrStatus.APPROVED.equals(pr.getStatus()) && !PrStatus.SOURCING.equals(pr.getStatus())) {
                throw new BizException(ErrorCode.PR_STATUS_INVALID,
                        "只有已审批或询价中的申请单可以下单，当前状态：" + pr.getStatus(),
                        Map.of("currentStatus", pr.getStatus()));
            }
            if (snapshot.lines().isEmpty()) {
                throw new BizException(ErrorCode.PR_LINES_EMPTY, "申请单没有明细，无法下单", null);
            }
            prId = pr.getId();
            expectDate = pr.getExpectDate();
            drafts = draftFromPr(snapshot.lines());
            source = "PR";
        }
        if (drafts.isEmpty()) {
            throw new BizException(ErrorCode.AWARD_MISSING,
                    "该询价单没有给供应商 " + supplierCode + " 的定标结果", Map.of("supplierCode", supplierCode));
        }

        BigDecimal total = Money.of(BigDecimal.ZERO);
        for (LineDraft draft : drafts) {
            total = Money.sum(total, draft.amount());
        }

        PoOrder order = new PoOrder();
        order.setNo(seqGenerator.next("PO"));
        order.setSupplierCode(supplierCode);
        order.setPrId(prId);
        order.setRfqId(rfqId);
        order.setStatus(PoStatus.DRAFT);
        order.setOrderDate(request.orderDate() == null ? LocalDate.now(ZONE) : request.orderDate());
        order.setTotalAmount(total);
        order.setCurrency(CURRENCY);
        order.setPaymentTerms(supplier.paymentTerms() == null ? 30 : supplier.paymentTerms());
        order.setSource(source);
        order.setRemark(request.remark() == null ? null : truncate(request.remark().strip(), 500));
        PoOrder saved = orderRepository.save(order);

        List<PoLine> lines = new ArrayList<>();
        int lineNo = 1;
        for (LineDraft draft : drafts) {
            PoLine line = new PoLine();
            line.setPoId(saved.getId());
            line.setLineNo(lineNo++);
            line.setItemId(draft.itemId());
            line.setItemCode(draft.itemCode());
            line.setQty(draft.qty());
            line.setUnitPrice(draft.unitPrice());
            line.setAmount(draft.amount());
            line.setReceivedQty(Money.of(BigDecimal.ZERO));
            line.setExpectDate(draft.expectDate() != null ? draft.expectDate() : expectDate);
            lines.add(line);
        }
        lineRepository.saveAll(lines);

        if (hasPr) {
            prService.transit(prId, null, PrStatus.ORDERED);
        }
        alertPrAmountGap(saved, total, prId);

        Map<Long, String> itemNames = itemNames(lines);
        return toView(saved, lines, prNoOf(prId), supplier.name(), itemNames);
    }

    // ------------------------------------------------------------------ 状态流转

    @Transactional
    public PoView submit(Long id) {
        PoOrder order = requireOrder(id);
        requireStatus(order, PoStatus.DRAFT, "只有草稿订单可以提交审批");
        order.setStatus(PoStatus.PENDING_APPROVAL);
        return detailAfterSave(order);
    }

    @Transactional
    public PoView approve(Long id) {
        PoOrder order = requireOrder(id);
        requireStatus(order, PoStatus.PENDING_APPROVAL, "只有待审批订单可以审批");
        order.setStatus(PoStatus.APPROVED);
        return detailAfterSave(order);
    }

    @Transactional
    public PoView cancel(Long id) {
        PoOrder order = requireOrder(id);
        List<PoLine> lines = lineRepository.findByPoIdOrderByLineNoAsc(id);
        boolean received = lines.stream().anyMatch(l -> l.getReceivedQty() != null && l.getReceivedQty().signum() > 0);
        if (received) {
            throw new BizException(ErrorCode.PO_HAS_RECEIPT, "订单已收货，不可取消", Map.of("no", order.getNo()));
        }
        if (!PoStatus.cancellable(order.getStatus())) {
            throw new BizException(ErrorCode.PR_STATUS_INVALID,
                    "当前订单状态不允许取消：" + order.getStatus(),
                    Map.of("currentStatus", order.getStatus()));
        }
        order.setStatus(PoStatus.CANCELLED);
        return detailAfterSave(order);
    }

    // ------------------------------------------------------------------ 内部

    private List<LineDraft> draftFromRfq(ScRfq rfq, String supplierCode) {
        List<ScAward> awarded = awardRepository.findByRfqIdOrderByItemIdAsc(rfq.getId()).stream()
                .filter(a -> supplierCode.equals(a.getSupplierCode()))
                .toList();
        if (awarded.isEmpty()) {
            throw new BizException(ErrorCode.AWARD_MISSING,
                    "该询价单没有给供应商 " + supplierCode + " 的定标结果",
                    Map.of("supplierCode", supplierCode));
        }
        Map<Long, BigDecimal> qtyByItem = rfqLineRepository.findByRfqIdOrderByLineNoAsc(rfq.getId()).stream()
                .collect(Collectors.toMap(ScRfqLine::getItemId, ScRfqLine::getQty, (a, b) -> a));
        Map<Long, MdmItem> items = itemsOf(awarded.stream().map(ScAward::getItemId).toList());

        List<LineDraft> drafts = new ArrayList<>();
        for (ScAward award : awarded) {
            BigDecimal qty = qtyByItem.get(award.getItemId());
            if (!Money.isPositive(qty)) {
                throw new BizException(ErrorCode.PO_AMOUNT_INVALID,
                        "询价行数量不合法，物料 itemId=" + award.getItemId(), null);
            }
            BigDecimal unitPrice = Money.of(award.getUnitPrice());
            requirePrice(unitPrice, award.getItemId());
            MdmItem item = items.get(award.getItemId());
            drafts.add(new LineDraft(award.getItemId(),
                    item == null ? "ITEM-" + award.getItemId() : item.getCode(),
                    Money.of(qty), unitPrice, Money.multiply(unitPrice, qty), null));
        }
        return drafts;
    }

    private List<LineDraft> draftFromPr(List<PrLine> prLines) {
        List<LineDraft> drafts = new ArrayList<>();
        for (PrLine line : prLines) {
            if (!Money.isPositive(line.getQty())) {
                throw new BizException(ErrorCode.PO_AMOUNT_INVALID,
                        "申请行数量不合法，行号 " + line.getLineNo(), null);
            }
            BigDecimal unitPrice = Money.of(line.getEstPrice());
            requirePrice(unitPrice, line.getItemId());
            drafts.add(new LineDraft(line.getItemId(), line.getItemCode(), Money.of(line.getQty()),
                    unitPrice, Money.multiply(unitPrice, line.getQty()), null));
        }
        // 保持申请单行号顺序，不按 itemId 重排：明细顺序应与来源单一致，便于对单
        return drafts;
    }

    private void requirePrice(BigDecimal unitPrice, Long itemId) {
        if (!Money.isNonNegative(unitPrice)) {
            throw new BizException(ErrorCode.PO_AMOUNT_INVALID, "单价不能为负，物料 itemId=" + itemId, null);
        }
    }

    private void requireNotDuplicated(Long rfqId, Long prId, String supplierCode) {
        List<PoOrder> exists = rfqId != null
                ? orderRepository.findByRfqIdAndSupplierCodeAndStatusNot(rfqId, supplierCode, PoStatus.CANCELLED)
                : orderRepository.findByPrIdAndSupplierCodeAndStatusNot(prId, supplierCode, PoStatus.CANCELLED);
        if (!exists.isEmpty()) {
            PoOrder first = exists.get(0);
            throw new BizException(ErrorCode.PR_STATUS_INVALID,
                    "同一来源已为该供应商生成订单 " + first.getNo() + "（状态 " + first.getStatus() + "），请先取消",
                    Map.of("no", first.getNo(), "currentStatus", first.getStatus()));
        }
    }

    private void alertPrAmountGap(PoOrder order, BigDecimal total, Long prId) {
        if (prId == null) {
            return;
        }
        PrRequisition pr = prRequisitionRepository.findById(prId).orElse(null);
        if (pr == null || !Money.isPositive(pr.getTotalAmount())) {
            return;
        }
        BigDecimal base = pr.getTotalAmount();
        BigDecimal gap = total.subtract(base).abs();
        BigDecimal ratio = gap.divide(base, 4, RoundingMode.HALF_UP);
        if (ratio.compareTo(PRICE_ALERT_RATIO) > 0) {
            changeLogStore.record(order.getId(), "total_amount", base.toPlainString(), total.toPlainString(),
                    "与申请预估金额差异 " + ratio.movePointRight(2).stripTrailingZeros().toPlainString() + "%");
        }
    }

    private PoView detailAfterSave(PoOrder order) {
        PoOrder saved = orderRepository.save(order);
        List<PoLine> lines = lineRepository.findByPoIdOrderByLineNoAsc(saved.getId());
        return toView(saved, lines, prNoOf(saved.getPrId()), supplierName(saved.getSupplierCode()), itemNames(lines));
    }

    private PoView toView(PoOrder order, List<PoLine> lines, String prNo, String supplierName,
                          Map<Long, String> itemNames) {
        BigDecimal received = Money.of(BigDecimal.ZERO);
        BigDecimal totalQty = Money.of(BigDecimal.ZERO);
        List<PoView.PoLineView> lineViews = new ArrayList<>();
        for (PoLine line : lines) {
            BigDecimal lineReceived = Money.of(line.getReceivedQty());
            received = Money.sum(received, lineReceived);
            totalQty = Money.sum(totalQty, line.getQty());
            lineViews.add(new PoView.PoLineView(
                    line.getId(),
                    line.getLineNo(),
                    line.getItemId(),
                    line.getItemCode(),
                    itemNames.get(line.getItemId()),
                    Money.of(line.getQty()),
                    Money.of(line.getUnitPrice()),
                    Money.of(line.getAmount()),
                    lineReceived,
                    line.getExpectDate()));
        }
        BigDecimal progress = totalQty.signum() == 0
                ? Money.of(BigDecimal.ZERO)
                : received.divide(totalQty, 4, RoundingMode.HALF_UP);
        return new PoView(order.getId(), order.getNo(), order.getSupplierCode(), supplierName,
                order.getPrId(), prNo, order.getRfqId(), order.getStatus(), order.getOrderDate(),
                Money.of(order.getTotalAmount()), order.getCurrency(), order.getPaymentTerms(),
                order.getSource(), order.getRemark(), progress, lineViews,
                order.getCreatedBy(), order.getCreatedAt(), order.getVersion());
    }

    private Specification<PoOrder> filter(String status, String supplierCode, LocalDate from, LocalDate to) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (status != null && !status.isBlank()) {
                predicates.add(cb.equal(root.get("status"), status.strip().toUpperCase()));
            }
            if (supplierCode != null && !supplierCode.isBlank()) {
                predicates.add(cb.equal(root.get("supplierCode"), supplierCode.strip()));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("orderDate"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("orderDate"), to));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private PoOrder requireOrder(Long id) {
        return orderRepository.findById(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "采购订单不存在：" + id));
    }

    private void requireStatus(PoOrder order, String expected, String message) {
        if (!expected.equals(order.getStatus())) {
            throw new BizException(ErrorCode.PR_STATUS_INVALID, message,
                    Map.of("currentStatus", order.getStatus()));
        }
    }

    private Map<Long, List<PoLine>> linesOf(List<Long> poIds) {
        return lineRepository.findByPoIdInOrderByPoIdAscLineNoAsc(poIds).stream()
                .collect(Collectors.groupingBy(PoLine::getPoId));
    }

    private Map<Long, String> itemNames(List<PoLine> lines) {
        Map<Long, String> names = new java.util.HashMap<>();
        itemsOf(lines.stream().map(PoLine::getItemId).toList()).forEach((id, item) -> names.put(id, item.getName()));
        return names;
    }

    private Map<Long, MdmItem> itemsOf(List<Long> itemIds) {
        return itemRepository.findAllById(itemIds).stream()
                .collect(Collectors.toMap(MdmItem::getId, Function.identity(), (a, b) -> a));
    }

    private Map<Long, String> prNosOf(List<PoOrder> orders) {
        List<Long> ids = orders.stream().map(PoOrder::getPrId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return prRequisitionRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(PrRequisition::getId, PrRequisition::getNo, (a, b) -> a));
    }

    private Map<String, String> supplierNames(List<PoOrder> orders) {
        Map<String, String> names = new java.util.HashMap<>();
        orders.stream().map(PoOrder::getSupplierCode).distinct().forEach(code -> {
            try {
                names.put(code, mdmService.supplier(code).name());
            } catch (RuntimeException e) {
                names.put(code, null);
            }
        });
        return names;
    }

    private String supplierName(String code) {
        if (code == null) {
            return null;
        }
        try {
            return mdmService.supplier(code).name();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String prNoOf(Long prId) {
        return prId == null ? null : prRequisitionRepository.findById(prId).map(PrRequisition::getNo).orElse(null);
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    /** 落库前的行草稿：金额在构造时就算好，避免 "先存后算" 的两段式。 */
    private record LineDraft(Long itemId, String itemCode, BigDecimal qty, BigDecimal unitPrice,
                             BigDecimal amount, LocalDate expectDate) {
    }
}
