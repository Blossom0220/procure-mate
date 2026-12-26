package com.procuremate.settlement.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.api.Money;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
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
import com.procuremate.settlement.api.dto.InvoiceRegisterRequest;
import com.procuremate.settlement.api.dto.InvoiceListItem;
import com.procuremate.settlement.api.dto.InvoiceView;
import com.procuremate.settlement.api.dto.MatchDiffView;
import com.procuremate.settlement.api.dto.MatchView;
import com.procuremate.settlement.api.dto.ToleranceView;
import com.procuremate.settlement.domain.InvoiceStatus;
import com.procuremate.settlement.domain.MatchResult;
import com.procuremate.settlement.domain.StInvoice;
import com.procuremate.settlement.domain.StMatchResult;
import com.procuremate.settlement.infra.StInvoiceRepository;
import com.procuremate.settlement.infra.StMatchResultRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 对账（docs/03 3.9、docs/05 5.4、docs/07 边界 23–25）。
 *
 * <p>三个刻意取舍，都写进 {@code docs/DECISIONS.md}：
 * <ul>
 *   <li><b>累计口径</b>：{@code st_invoice} 只有总额、没有物料明细行，逐张比对会让"分次开票"
 *       （docs/07 边界 25）永远落 AMOUNT_DIFF。所以数量按 {@code ΣpoQty vs ΣgrQty}、金额按
 *       "该 PO 累计开票净额 vs 已收数量应付金额"比对。</li>
 *   <li><b>PRICE_DIFF 暂不产生</b>：单价差异需要发票行单价才能与 PO 单价逐行比，缺明细行时它与
 *       AMOUNT_DIFF 是同一个判据。枚举保留、口径记欠账，待 {@code st_invoice_line} 落地再启用。</li>
 *   <li><b>差异不阻断</b>：{@code 70001} 在 {@link ErrorCode} 里映射 200，服务写完匹配结果再抛
 *       {@link BizException} 携带 {@link MatchView}，所以事务必须 {@code noRollbackFor}，
 *       否则"标记差异"这一步会跟着回滚。</li>
 * </ul>
 */
@Service
public class SettlementService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal ZERO = Money.of(BigDecimal.ZERO);
    /** docs/07 边界 25：累计开票超过订单金额 110% 告警，不阻断。 */
    private static final BigDecimal ALERT_RATIO = new BigDecimal("1.10");

    private final StInvoiceRepository invoiceRepository;
    private final StMatchResultRepository matchRepository;
    private final PoOrderRepository orderRepository;
    private final PoLineRepository lineRepository;
    private final MdmService mdmService;
    private final MdmItemRepository itemRepository;
    private final BizSeqGenerator seqGenerator;
    private final ObjectMapper objectMapper;
    private final BigDecimal qtyPct;
    private final BigDecimal amountPct;

    public SettlementService(StInvoiceRepository invoiceRepository,
                             StMatchResultRepository matchRepository,
                             PoOrderRepository orderRepository,
                             PoLineRepository lineRepository,
                             MdmService mdmService,
                             MdmItemRepository itemRepository,
                             BizSeqGenerator seqGenerator,
                             ObjectMapper objectMapper,
                             @Value("${settlement.match.qty-pct:0.02}") BigDecimal qtyPct,
                             @Value("${settlement.match.amount-pct:0.01}") BigDecimal amountPct) {
        this.invoiceRepository = invoiceRepository;
        this.matchRepository = matchRepository;
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.mdmService = mdmService;
        this.itemRepository = itemRepository;
        this.seqGenerator = seqGenerator;
        this.objectMapper = objectMapper;
        this.qtyPct = qtyPct;
        this.amountPct = amountPct;
    }

    // ------------------------------------------------------------------ 登记

    /**
     * 登记发票。PO 不存在 / 已取消 → {@code 70002}（docs/07 第 55 行：发票关联无效）。
     */
    @Transactional
    public InvoiceView register(InvoiceRegisterRequest request) {
        PoOrder order = orderRepository.findById(request.poId())
                .orElseThrow(() -> new BizException(ErrorCode.INVOICE_PO_MISMATCH,
                        "采购订单不存在：" + request.poId(), Map.of("poId", request.poId())));
        if (PoStatus.CANCELLED.equals(order.getStatus())) {
            throw new BizException(ErrorCode.INVOICE_PO_MISMATCH,
                    "采购订单已取消，不能登记发票：" + order.getNo(),
                    Map.of("poId", order.getId(), "currentStatus", order.getStatus()));
        }
        BigDecimal amount = Money.of(request.amount());
        BigDecimal tax = request.taxAmount() == null ? ZERO : Money.of(request.taxAmount());
        if (amount.signum() <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "发票金额必须大于 0", null);
        }
        if (tax.signum() < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "税额不能为负", null);
        }

        BigDecimal already = invoicedNet(order.getId());
        BigDecimal cumulative = Money.sum(already, netAmount(amount, tax));

        StInvoice invoice = new StInvoice();
        invoice.setNo(seqGenerator.next("INV"));
        invoice.setInvoiceNo(request.invoiceNo() == null || request.invoiceNo().isBlank()
                ? null : truncate(request.invoiceNo().strip(), 64));
        invoice.setSupplierCode(order.getSupplierCode());
        invoice.setPoId(order.getId());
        invoice.setAmount(amount);
        invoice.setTaxAmount(tax);
        invoice.setInvoiceDate(request.invoiceDate());
        invoice.setStatus(InvoiceStatus.REGISTERED);
        StInvoice saved = invoiceRepository.save(invoice);

        return toView(saved, order, null, warningOf(order, cumulative));
    }

    // ------------------------------------------------------------------ 查询

    /**
     * 发票列表（前端配套端点）。过滤项均可空，按创建时间倒序、id 倒序；
     * 批量取订单、供应商名称与最近匹配结果，避免 N+1。
     */
    @Transactional(readOnly = true)
    public PageResult<InvoiceListItem> list(String status, Long poId, String supplierCode,
                                             String keyword, PageQuery query) {
        InvoiceStatus statusFilter = parseStatus(status);
        String normalizedSupplier = blankToNull(supplierCode);
        String normalizedKeyword = blankToNull(keyword);
        if (normalizedKeyword != null) {
            normalizedKeyword = "%" + normalizedKeyword.toLowerCase() + "%";
        }
        Page<StInvoice> page = invoiceRepository.search(statusFilter, poId, normalizedSupplier,
                normalizedKeyword, PageRequest.of(query.page() - 1, query.size()));
        List<StInvoice> invoices = page.getContent();
        if (invoices.isEmpty()) {
            return PageResult.of(List.of(), page.getTotalElements(), query.page(), query.size());
        }

        List<Long> poIds = invoices.stream().map(StInvoice::getPoId).filter(Objects::nonNull).distinct().toList();
        Map<Long, PoOrder> orders = orderRepository.findAllById(poIds).stream()
                .collect(Collectors.toMap(PoOrder::getId, Function.identity(), (a, b) -> a));

        Map<Long, StMatchResult> latestMatches = new HashMap<>();
        matchRepository.findByInvoiceIdInOrderByIdDesc(
                        invoices.stream().map(StInvoice::getId).toList())
                .forEach(record -> latestMatches.putIfAbsent(record.getInvoiceId(), record));

        Map<String, String> supplierNames = new LinkedHashMap<>();
        List<InvoiceListItem> items = new ArrayList<>();
        for (StInvoice invoice : invoices) {
            PoOrder order = orders.get(invoice.getPoId());
            String code = invoice.getSupplierCode();
            String supplierName = null;
            if (code != null) {
                supplierName = supplierNames.computeIfAbsent(code, c -> {
                    try {
                        SupplierView supplier = mdmService.supplier(c);
                        return supplier == null ? null : supplier.name();
                    } catch (RuntimeException ignored) {
                        return null;
                    }
                });
            }
            StMatchResult match = latestMatches.get(invoice.getId());
            items.add(new InvoiceListItem(
                    invoice.getId(),
                    invoice.getNo(),
                    invoice.getInvoiceNo(),
                    invoice.getPoId(),
                    order == null ? null : order.getNo(),
                    code,
                    supplierName,
                    Money.of(invoice.getAmount()),
                    Money.of(invoice.getTaxAmount()),
                    netAmount(invoice.getAmount(), invoice.getTaxAmount()),
                    invoice.getInvoiceDate(),
                    invoice.getStatus().name(),
                    match == null ? null : match.getResult().name(),
                    match == null ? null : match.getCreatedAt(),
                    invoice.getCreatedAt()));
        }
        return PageResult.of(items, page.getTotalElements(), query.page(), query.size());
    }

    public InvoiceView detail(Long id) {
        StInvoice invoice = requireInvoice(id);
        PoOrder order = orderRepository.findById(invoice.getPoId()).orElse(null);
        List<StMatchResult> history = matchRepository.findByInvoiceIdOrderByIdDesc(invoice.getId());
        MatchView match = history.isEmpty() ? null : toMatchView(order, invoice, history.get(0), null);
        BigDecimal cumulative = invoicedNet(invoice.getPoId());
        return toView(invoice, order, match, warningOf(order, cumulative));
    }

    // ------------------------------------------------------------------ 三单匹配

    @Transactional(noRollbackFor = BizException.class)
    public MatchView match(Long id) {
        StInvoice invoice = requireInvoice(id);
        PoOrder order = orderRepository.findById(invoice.getPoId())
                .orElseThrow(() -> new BizException(ErrorCode.INVOICE_PO_MISMATCH,
                        "发票关联的采购订单不存在：" + invoice.getPoId(), Map.of("invoiceId", invoice.getId())));
        if (InvoiceStatus.PAID.equals(invoice.getStatus())) {
            throw new BizException(ErrorCode.PR_STATUS_INVALID, "已付款发票不能重新匹配",
                    Map.of("currentStatus", invoice.getStatus().name()));
        }

        List<PoLine> lines = lineRepository.findByPoIdOrderByLineNoAsc(order.getId());
        if (lines.isEmpty()) {
            throw new BizException(ErrorCode.INVOICE_PO_MISMATCH,
                    "采购订单没有明细，无法匹配：" + order.getNo(), Map.of("poId", order.getId()));
        }
        BigDecimal grTotal = ZERO;
        for (PoLine line : lines) {
            grTotal = Money.sum(grTotal, Money.of(line.getReceivedQty()));
        }
        if (grTotal.signum() == 0) {
            throw new BizException(ErrorCode.INVOICE_PO_MISMATCH,
                    "该订单没有已过账的收货记录，无法三单匹配：" + order.getNo(),
                    Map.of("poId", order.getId(), "poNo", order.getNo()));
        }

        BigDecimal poAmount = ZERO;
        BigDecimal receivedAmount = ZERO;
        for (PoLine line : lines) {
            poAmount = Money.sum(poAmount, Money.of(line.getAmount()));
            receivedAmount = Money.sum(receivedAmount,
                    Money.multiply(Money.of(line.getUnitPrice()), Money.of(line.getReceivedQty())));
        }
        BigDecimal invoicedAmount = invoicedNet(order.getId());

        boolean qtyDiff = false;
        List<MatchDiffView> diffs = new ArrayList<>();
        Map<Long, String> itemNames = itemNames(lines);
        for (PoLine line : lines) {
            BigDecimal poQty = Money.of(line.getQty());
            BigDecimal grQty = Money.of(line.getReceivedQty());
            BigDecimal invoicedQty = invoicedQtyOf(line, poAmount, invoicedAmount);
            BigDecimal diffQty = invoicedQty.subtract(grQty);
            // docs/05 5.4：|poQty - grQty| / poQty > qtyPct
            if (exceeds(poQty.subtract(grQty).abs(), poQty, qtyPct)) {
                qtyDiff = true;
            }
            diffs.add(new MatchDiffView(line.getItemCode(), itemNames.get(line.getItemId()),
                    poQty, grQty, invoicedQty, diffQty, Money.of(line.getUnitPrice())));
        }
        // docs/05 5.4：|发票净额 - Σ(grQty × 单价)| / 应收 > amountPct
        boolean amountDiff = exceeds(invoicedAmount.subtract(receivedAmount).abs(), receivedAmount, amountPct);
        MatchResult result = qtyDiff ? MatchResult.QTY_DIFF
                : amountDiff ? MatchResult.AMOUNT_DIFF
                : MatchResult.MATCHED;

        StMatchResult saved = persist(order, invoice, result, diffs);
        invoice.setStatus(MatchResult.MATCHED.equals(result) ? InvoiceStatus.MATCHED : InvoiceStatus.MISMATCH);
        invoiceRepository.save(invoice);

        MatchView view = toMatchView(order, invoice, saved, receivedAmount);
        if (!MatchResult.MATCHED.equals(result)) {
            throw new BizException(ErrorCode.MATCH_HAS_DIFF,
                    "三单匹配存在差异：" + result.name() + "，差异已记录，请人工处理", view);
        }
        return view;
    }

    // ------------------------------------------------------------------ 内部

    private StMatchResult persist(PoOrder order, StInvoice invoice, MatchResult result, List<MatchDiffView> diffs) {
        StMatchResult record = new StMatchResult();
        record.setInvoiceId(invoice.getId());
        record.setPoId(order.getId());
        record.setResult(result);
        record.setCreatedAt(LocalDateTime.now(ZONE));
        try {
            record.setDiffDetail(objectMapper.writeValueAsString(diffs));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("差异明细序列化失败", e);
        }
        return matchRepository.save(record);
    }

    /**
     * 发票金额反推行数量：发票按金额比例分摊到各订单行后除以行单价。
     *
     * <p>订单金额为 0（免费料）时无法按比例分摊，退回平均分。
     */
    private BigDecimal invoicedQtyOf(PoLine line, BigDecimal poAmount, BigDecimal invoicedAmount) {
        BigDecimal unitPrice = Money.of(line.getUnitPrice());
        if (unitPrice == null || unitPrice.signum() <= 0 || invoicedAmount.signum() <= 0) {
            return ZERO;
        }
        BigDecimal share;
        if (poAmount.signum() > 0) {
            share = Money.of(line.getAmount()).divide(poAmount, 8, RoundingMode.HALF_UP);
        } else {
            share = BigDecimal.ONE;
        }
        return invoicedAmount.multiply(share).divide(unitPrice, Money.SCALE, RoundingMode.HALF_UP);
    }

    /** |diff| / base > pct；base 为 0 时任何非零差异都算超阈值。 */
    private boolean exceeds(BigDecimal diff, BigDecimal base, BigDecimal pct) {
        if (base.signum() <= 0) {
            return diff.signum() > 0;
        }
        return diff.divide(base, 8, RoundingMode.HALF_UP).compareTo(pct) > 0;
    }

    private BigDecimal invoicedNet(Long poId) {
        BigDecimal total = ZERO;
        for (StInvoice invoice : invoiceRepository.findByPoIdOrderByIdAsc(poId)) {
            total = Money.sum(total, netAmount(invoice.getAmount(), invoice.getTaxAmount()));
        }
        return total;
    }

    private BigDecimal netAmount(BigDecimal amount, BigDecimal tax) {
        BigDecimal net = Money.of(amount).subtract(Money.of(tax == null ? ZERO : tax));
        return net.signum() < 0 ? ZERO : Money.of(net);
    }

    /** docs/07 边界 25：累计开票金额超订单金额 110% 时给提醒，不阻断。 */
    private String warningOf(PoOrder order, BigDecimal cumulative) {
        if (order == null || !Money.isPositive(order.getTotalAmount())) {
            return null;
        }
        BigDecimal limit = Money.of(order.getTotalAmount()).multiply(ALERT_RATIO);
        if (cumulative.compareTo(limit) <= 0) {
            return null;
        }
        return "累计开票金额 " + cumulative.toPlainString() + " 已超过订单金额 "
                + order.getTotalAmount().toPlainString() + " 的 110%，请复核";
    }

    private InvoiceView toView(StInvoice invoice, PoOrder order, MatchView match, String warning) {
        String supplierName = null;
        try {
            SupplierView supplier = mdmService.supplier(invoice.getSupplierCode());
            supplierName = supplier == null ? null : supplier.name();
        } catch (RuntimeException ignored) {
            // 主数据缺失不影响发票详情
        }
        return new InvoiceView(invoice.getId(), invoice.getNo(), invoice.getInvoiceNo(),
                invoice.getPoId(), order == null ? null : order.getNo(),
                invoice.getSupplierCode(), supplierName,
                Money.of(invoice.getAmount()), Money.of(invoice.getTaxAmount()),
                netAmount(invoice.getAmount(), invoice.getTaxAmount()),
                invoice.getInvoiceDate(), invoice.getStatus().name(), warning, match,
                invoice.getCreatedBy(), invoice.getCreatedAt(), invoice.getVersion());
    }

    private MatchView toMatchView(PoOrder order, StInvoice invoice, StMatchResult record, BigDecimal receivedAmount) {
        List<MatchDiffView> diffs;
        try {
            diffs = record.getDiffDetail() == null || record.getDiffDetail().isBlank()
                    ? List.of()
                    : objectMapper.readValue(record.getDiffDetail(),
                    objectMapper.getTypeFactory().constructCollectionType(List.class, MatchDiffView.class));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("差异明细反序列化失败", e);
        }
        BigDecimal received = receivedAmount == null ? sumReceived(order) : receivedAmount;
        BigDecimal invoiced = invoicedNet(order.getId());
        return new MatchView(invoice.getId(), invoice.getInvoiceNo(), invoice.getStatus().name(),
                order.getId(), order.getNo(), record.getResult(), received, received, invoiced,
                diffs, new ToleranceView(qtyPct, amountPct), record.getCreatedAt());
    }

    private BigDecimal sumReceived(PoOrder order) {
        BigDecimal total = ZERO;
        for (PoLine line : lineRepository.findByPoIdOrderByLineNoAsc(order.getId())) {
            total = Money.sum(total, Money.multiply(Money.of(line.getUnitPrice()), Money.of(line.getReceivedQty())));
        }
        return total;
    }

    private Map<Long, String> itemNames(List<PoLine> lines) {
        Map<Long, String> names = new HashMap<>();
        List<Long> ids = lines.stream().map(PoLine::getItemId).distinct().toList();
        if (ids.isEmpty()) {
            return names;
        }
        itemRepository.findAllById(ids).forEach(item -> names.put(item.getId(), item.getName()));
        return names;
    }

    private StInvoice requireInvoice(Long id) {
        return invoiceRepository.findById(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "发票不存在：" + id, Map.of("invoiceId", id)));
    }

    private InvoiceStatus parseStatus(String status) {
        String normalized = blankToNull(status);
        if (normalized == null) {
            return null;
        }
        try {
            return InvoiceStatus.valueOf(normalized.toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "非法发票状态：" + status + "，可选 REGISTERED/MATCHED/MISMATCH/PAID", null);
        }
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
