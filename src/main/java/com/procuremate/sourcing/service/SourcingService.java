package com.procuremate.sourcing.service;

import com.procuremate.common.api.Money;
import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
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
import com.procuremate.sourcing.api.dto.ComparisonView;
import com.procuremate.sourcing.api.dto.QuoteRequest;
import com.procuremate.sourcing.api.dto.RfqCreateRequest;
import com.procuremate.sourcing.api.dto.RfqListItem;
import com.procuremate.sourcing.api.dto.RfqView;
import com.procuremate.sourcing.domain.QuoteStatus;
import com.procuremate.sourcing.domain.RfqStatus;
import com.procuremate.sourcing.domain.ScAward;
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
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 询价比价（docs/03 3.6、docs/05 5.2）。
 *
 * <p>一条业务主线：已审批 PR → 建询价单（APPROVED→SOURCING）→ 录报价（DRAFT/SENT→QUOTING）
 * → 比价 → 定标（全部分配后 CLOSED）。
 *
 * <p>几个刻意的取舍：
 * <ul>
 *   <li>报价是 {@code (rfq_id, supplier_code)} 唯一，重复录入按<b>全量覆盖</b>处理（docs/07 边界 14），
 *       而不是报错——采购员改价再传一次是常态；</li>
 *   <li>但<b>已定标</b>的供应商再改报价会被拦成 40005，否则下游按定标价生成的 PO 会和报价对不上；</li>
 *   <li>定标价以报价单为准，客户端传的 {@code unitPrice} 只做展示校验不参与落库；</li>
 *   <li>RFQ 号码用 {@code RFQ+yyyyMM+4}，与 PR/PO 同一套 {@link BizSeqGenerator}。</li>
 * </ul>
 */
@Service
public class SourcingService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final ScRfqRepository rfqRepository;
    private final ScRfqLineRepository rfqLineRepository;
    private final ScQuoteRepository quoteRepository;
    private final ScQuoteLineRepository quoteLineRepository;
    private final ScAwardRepository awardRepository;
    private final RfqSupplierStore supplierStore;
    private final PrService prService;
    private final PrLineRepository prLineRepository;
    private final PrRequisitionRepository requisitionRepository;
    private final MdmService mdmService;
    private final BizSeqGenerator seqGenerator;

    public SourcingService(ScRfqRepository rfqRepository,
                           ScRfqLineRepository rfqLineRepository,
                           ScQuoteRepository quoteRepository,
                           ScQuoteLineRepository quoteLineRepository,
                           ScAwardRepository awardRepository,
                           RfqSupplierStore supplierStore,
                           PrService prService,
                           PrLineRepository prLineRepository,
                           PrRequisitionRepository requisitionRepository,
                           MdmService mdmService,
                           BizSeqGenerator seqGenerator) {
        this.rfqRepository = rfqRepository;
        this.rfqLineRepository = rfqLineRepository;
        this.quoteRepository = quoteRepository;
        this.quoteLineRepository = quoteLineRepository;
        this.awardRepository = awardRepository;
        this.supplierStore = supplierStore;
        this.prService = prService;
        this.prLineRepository = prLineRepository;
        this.requisitionRepository = requisitionRepository;
        this.mdmService = mdmService;
        this.seqGenerator = seqGenerator;
    }

    // ------------------------------------------------------------------ 建单

    @Transactional
    public RfqView create(RfqCreateRequest request) {
        PrService.Snapshot snapshot = prService.snapshot(request.prId());
        PrRequisition pr = snapshot.requisition();
        if (!PrStatus.APPROVED.equals(pr.getStatus())) {
            throw new BizException(ErrorCode.PR_STATUS_INVALID,
                    "只有已审批的申请单可以询价，当前状态：" + pr.getStatus(),
                    Map.of("currentStatus", pr.getStatus()));
        }
        if (snapshot.lines().isEmpty()) {
            throw new BizException(ErrorCode.PR_LINES_EMPTY, "申请单没有明细，无法询价", null);
        }

        List<String> codes = normalizeSuppliers(request.supplierCodes());

        ScRfq rfq = new ScRfq();
        rfq.setNo(seqGenerator.next("RFQ"));
        rfq.setPrId(pr.getId());
        rfq.setStatus(RfqStatus.DRAFT);
        rfq.setDeadline(parseDeadline(request.deadline()));
        ScRfq saved = rfqRepository.save(rfq);

        List<ScRfqLine> lines = new ArrayList<>();
        for (PrLine prLine : snapshot.lines()) {
            ScRfqLine line = new ScRfqLine();
            line.setRfqId(saved.getId());
            line.setLineNo(prLine.getLineNo());
            line.setItemId(prLine.getItemId());
            line.setQty(Money.of(prLine.getQty()));
            lines.add(line);
        }
        rfqLineRepository.saveAll(lines);
        supplierStore.insertAll(saved.getId(), codes);

        prService.transit(pr.getId(), PrStatus.APPROVED, PrStatus.SOURCING);
        return detail(saved.getId());
    }

    // ------------------------------------------------------------------ 详情

    /**
     * 询价单列表（前端需求补充，docs/03 3.6 原契约只有详情端点）。
     *
     * <p>条件：{@code prId} 等值、{@code status} 等值（去空格转大写）、{@code keyword} 对单号模糊。
     * 排序固定为创建时间倒序、主键倒序，与 PR/PO 列表保持一致；返回轻量汇总行，不拉报价明细。
     */
    @Transactional(readOnly = true)
    public PageResult<RfqListItem> list(Long prId, String status, String keyword, PageQuery pageQuery) {
        Page<ScRfq> page = rfqRepository.findAll(filter(prId, status, keyword),
                PageRequest.of(pageQuery.page() - 1, pageQuery.size(),
                        Sort.by("createdAt").descending().and(Sort.by("id").descending())));
        List<ScRfq> content = page.getContent();
        if (content.isEmpty()) {
            return PageResult.of(List.of(), page.getTotalElements(), pageQuery.page(), pageQuery.size());
        }

        List<Long> ids = content.stream().map(ScRfq::getId).toList();
        List<Long> prIds = content.stream().map(ScRfq::getPrId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, String> prNoById = prIds.isEmpty() ? Map.of()
                : requisitionRepository.findAllById(prIds).stream()
                .collect(Collectors.toMap(PrRequisition::getId,
                        r -> r.getNo() == null ? "" : r.getNo(), (a, b) -> a));

        Map<Long, Long> lineCounts = rfqLineRepository.findByRfqIdInOrderByRfqIdAscLineNoAsc(ids).stream()
                .collect(Collectors.groupingBy(ScRfqLine::getRfqId, Collectors.counting()));
        Map<Long, Long> quoteCounts = quoteRepository.findByRfqIdInOrderByRfqIdAscSupplierCodeAsc(ids).stream()
                .collect(Collectors.groupingBy(ScQuote::getRfqId, Collectors.counting()));
        Map<Long, Long> awardCounts = awardRepository.findByRfqIdInOrderByRfqIdAscItemIdAsc(ids).stream()
                .collect(Collectors.groupingBy(ScAward::getRfqId, Collectors.counting()));
        Map<Long, List<String>> supplierCodes = supplierStore.codesFor(ids);

        List<RfqListItem> items = content.stream().map(rfq -> new RfqListItem(
                rfq.getId(), rfq.getNo(), rfq.getPrId(), prNoById.get(rfq.getPrId()),
                rfq.getStatus(), rfq.getDeadline(), rfq.getCreatedBy(), rfq.getCreatedAt(),
                rfq.getVersion(), supplierCodes.getOrDefault(rfq.getId(), List.of()),
                lineCounts.getOrDefault(rfq.getId(), 0L).intValue(),
                quoteCounts.getOrDefault(rfq.getId(), 0L).intValue(),
                awardCounts.getOrDefault(rfq.getId(), 0L).intValue())).toList();
        return PageResult.of(items, page.getTotalElements(), pageQuery.page(), pageQuery.size());
    }

    @Transactional(readOnly = true)
    public RfqView detail(Long id) {
        ScRfq rfq = requireRfq(id);
        PrRequisition pr = prService.snapshot(rfq.getPrId()).requisition();
        List<PrLine> prLines = prLineRepository.findByPrIdOrderByLineNoAsc(rfq.getPrId());
        Map<Long, PrLine> byItemId = prLines.stream()
                .collect(Collectors.toMap(PrLine::getItemId, l -> l, (a, b) -> a));

        List<RfqView.RfqLineView> lines = rfqLineRepository.findByRfqIdOrderByLineNoAsc(id).stream()
                .map(line -> {
                    PrLine prLine = byItemId.get(line.getItemId());
                    return new RfqView.RfqLineView(line.getLineNo(), line.getItemId(),
                            prLine == null ? null : prLine.getItemCode(),
                            prLine == null ? null : prLine.getItemName(),
                            line.getQty(),
                            prLine == null ? null : prLine.getUnit());
                })
                .toList();

        List<ScQuote> quotes = quoteRepository.findByRfqIdOrderBySupplierCodeAsc(id);
        Map<String, String> nameByCode = supplierNames(quotes.stream().map(ScQuote::getSupplierCode).toList());
        Map<String, String> itemNameByCode = prLines.stream()
                .collect(Collectors.toMap(PrLine::getItemCode, PrLine::getItemName, (a, b) -> a));
        List<RfqView.QuoteView> quoteViews = quotes.stream()
                .map(quote -> toQuoteView(quote, nameByCode, itemNameByCode))
                .toList();

        List<RfqView.AwardView> awards = awardRepository.findByRfqIdOrderByItemIdAsc(id).stream()
                .map(award -> {
                    PrLine prLine = byItemId.get(award.getItemId());
                    return new RfqView.AwardView(
                            prLine == null ? null : prLine.getItemCode(),
                            award.getSupplierCode(),
                            award.getUnitPrice(),
                            award.getScore() == null ? null : award.getScore().setScale(2, RoundingMode.HALF_UP).toPlainString(),
                            award.getReason(),
                            award.getDecidedBy(),
                            award.getCreatedAt());
                })
                .toList();

        return new RfqView(rfq.getId(), rfq.getNo(), rfq.getPrId(), pr.getNo(), rfq.getStatus(),
                rfq.getDeadline(), rfq.getCreatedBy(), rfq.getCreatedAt(), rfq.getVersion(),
                supplierStore.codes(id), lines, quoteViews, awards);
    }

    // ------------------------------------------------------------------ 录报价

    @Transactional
    public RfqView recordQuote(Long rfqId, QuoteRequest request) {
        ScRfq rfq = requireRfq(rfqId);
        if (RfqStatus.CLOSED.equals(rfq.getStatus())) {
            throw new BizException(ErrorCode.PR_STATUS_INVALID, "询价单已关闭，不能再录报价", null);
        }
        String code = request.supplierCode() == null ? "" : request.supplierCode().strip();
        if (!supplierStore.contains(rfqId, code)) {
            throw new BizException(ErrorCode.SUPPLIER_NOT_INVITED, "供应商未受邀：" + code, null);
        }
        SupplierView supplier = mdmService.supplier(code);
        if (!Boolean.TRUE.equals(supplier.enabled())) {
            throw new BizException(ErrorCode.SUPPLIER_DISABLED, "供应商已停用：" + code, null);
        }
        if (request.validUntil() != null && request.validUntil().isBefore(LocalDate.now())) {
            throw new BizException(ErrorCode.QUOTE_EXPIRED, "报价有效期早于今天：" + request.validUntil(), null);
        }

        List<PrLine> prLines = prLineRepository.findByPrIdOrderByLineNoAsc(rfq.getPrId());
        Map<String, PrLine> byCode = prLines.stream()
                .collect(Collectors.toMap(PrLine::getItemCode, l -> l, (a, b) -> a));

        // 已定标的供应商不允许再改报价，否则 PO 与报价会不一致
        if (awardRepository.existsByRfqIdAndSupplierCode(rfqId, code)) {
            throw new BizException(ErrorCode.QUOTE_DUPLICATED, "该供应商的报价已定标，不可修改", null);
        }

        List<ScQuoteLine> newLines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO.setScale(Money.SCALE);
        Set<String> seen = new HashSet<>();
        for (QuoteRequest.QuoteLineRequest raw : request.lines()) {
            String itemCode = raw.itemCode() == null ? "" : raw.itemCode().strip();
            PrLine prLine = byCode.get(itemCode);
            if (prLine == null) {
                throw new BizException(ErrorCode.ITEM_NOT_IN_RFQ, "物料不在询价范围内：" + itemCode, null);
            }
            if (!seen.add(itemCode)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "同一物料重复报价：" + itemCode, null);
            }
            BigDecimal unitPrice = Money.of(raw.unitPrice());
            BigDecimal qty = Money.of(raw.qty());
            if (unitPrice.signum() < 0 || qty.signum() <= 0) {
                throw new BizException(ErrorCode.PARAM_INVALID, "单价不能为负、数量必须大于 0：" + itemCode, null);
            }
            BigDecimal amount = Money.multiply(unitPrice, qty);
            ScQuoteLine line = new ScQuoteLine();
            line.setItemId(prLine.getItemId());
            line.setItemCode(itemCode);
            line.setUnitPrice(unitPrice);
            line.setQty(qty);
            line.setAmount(amount);
            line.setLeadTimeDays(request.leadTimeDays());
            newLines.add(line);
            total = Money.sum(total, amount);
        }

        ScQuote quote = quoteRepository.findByRfqIdAndSupplierCode(rfqId, code).orElseGet(ScQuote::new);
        quote.setRfqId(rfqId);
        quote.setSupplierCode(code);
        quote.setStatus(QuoteStatus.SUBMITTED);
        quote.setValidUntil(request.validUntil());
        quote.setLeadTimeDays(request.leadTimeDays());
        quote.setTotalAmount(total);
        if (quote.getSource() == null) {
            quote.setSource("MANUAL");
        }
        ScQuote saved = quoteRepository.save(quote);

        quoteLineRepository.deleteByQuoteId(saved.getId());
        for (ScQuoteLine line : newLines) {
            line.setQuoteId(saved.getId());
        }
        quoteLineRepository.saveAll(newLines);

        if (RfqStatus.DRAFT.equals(rfq.getStatus()) || RfqStatus.SENT.equals(rfq.getStatus())) {
            rfq.setStatus(RfqStatus.QUOTING);
            rfqRepository.save(rfq);
        }
        return detail(rfqId);
    }

    // ------------------------------------------------------------------ 比价

    @Transactional(readOnly = true)
    public ComparisonView comparison(Long rfqId) {
        requireRfq(rfqId);
        ComparisonView view = buildComparison(rfqId);
        return new ComparisonView(view.rfqId(), view.items(), null);
    }

    /** 比价主体，定标复用（避免两处口径漂移）。 */
    private ComparisonView buildComparison(Long rfqId) {
        ScRfq rfq = requireRfq(rfqId);
        List<PrLine> prLines = prLineRepository.findByPrIdOrderByLineNoAsc(rfq.getPrId());
        Map<Long, PrLine> byItemId = prLines.stream()
                .collect(Collectors.toMap(PrLine::getItemId, l -> l, (a, b) -> a));

        List<ScQuote> allQuotes = quoteRepository.findByRfqIdOrderBySupplierCodeAsc(rfqId);
        LocalDate today = LocalDate.now();
        List<ScQuote> validQuotes = allQuotes.stream()
                .filter(q -> q.getValidUntil() == null || !q.getValidUntil().isBefore(today))
                .toList();
        if (validQuotes.isEmpty()) {
            throw new BizException(ErrorCode.NO_VALID_QUOTE,
                    allQuotes.isEmpty() ? "尚未收到报价，无法比价" : "所有报价均已过期，请重新询价", null);
        }

        // 空 IN () 在部分数据库会报语法错，没报价时直接给空表
        Map<Long, List<ScQuoteLine>> linesByQuote = validQuotes.isEmpty()
                ? Map.of()
                : quoteLineRepository
                .findByQuoteIdInOrderByQuoteIdAscItemCodeAsc(validQuotes.stream().map(ScQuote::getId).toList())
                .stream()
                .collect(Collectors.groupingBy(ScQuoteLine::getQuoteId));

        Map<String, String> nameByCode = supplierNames(validQuotes.stream().map(ScQuote::getSupplierCode).toList());
        Map<String, SupplierScore> scoreByCode = new HashMap<>();
        Map<String, Integer> masterLeadByCode = new HashMap<>();

        List<ComparisonView.ItemComparison> items = new ArrayList<>();
        for (ScRfqLine rfqLine : rfqLineRepository.findByRfqIdOrderByLineNoAsc(rfqId)) {
            PrLine prLine = byItemId.get(rfqLine.getItemId());

            // 该行所有有效报价
            List<ScQuoteLine> offerLines = new ArrayList<>();
            List<ScQuote> offerQuotes = new ArrayList<>();
            for (ScQuote quote : validQuotes) {
                for (ScQuoteLine line : linesByQuote.getOrDefault(quote.getId(), List.of())) {
                    if (rfqLine.getItemId().equals(line.getItemId())) {
                        offerLines.add(line);
                        offerQuotes.add(quote);
                        break;
                    }
                }
            }
            if (offerLines.isEmpty()) {
                items.add(new ComparisonView.ItemComparison(
                        prLine == null ? null : prLine.getItemCode(),
                        prLine == null ? null : prLine.getItemName(),
                        rfqLine.getQty(), null, List.of()));
                continue;
            }

            BigDecimal bestPrice = offerLines.stream().map(ScQuoteLine::getUnitPrice)
                    .min(Comparator.naturalOrder()).orElseThrow();
            int minLead = offerQuotes.stream()
                    .mapToInt(q -> effectiveLead(q, masterLeadByCode))
                    .min().orElse(0);

            List<ComparisonView.QuoteComparison> comparisons = new ArrayList<>();
            BigDecimal bestWeighted = null;
            int bestIndex = -1;
            for (int i = 0; i < offerLines.size(); i++) {
                ScQuoteLine line = offerLines.get(i);
                ScQuote quote = offerQuotes.get(i);
                SupplierScore score = scoreByCode.computeIfAbsent(quote.getSupplierCode(), mdmService::supplierScore);
                SourcingScore.Detail detail = SourcingScore.score(
                        new SourcingScore.QuoteInput(line.getUnitPrice(), effectiveLead(quote, masterLeadByCode),
                                score.onTimeRate(), score.qualityRate()),
                        bestPrice, minLead);
                comparisons.add(new ComparisonView.QuoteComparison(
                        quote.getSupplierCode(),
                        nameByCode.get(quote.getSupplierCode()),
                        line.getUnitPrice(),
                        effectiveLead(quote, masterLeadByCode) == 0 ? null : effectiveLead(quote, masterLeadByCode),
                        quote.getValidUntil(),
                        detail.weighted().toPlainString(),
                        rateText(score.onTimeRate()),
                        rateText(score.qualityRate()),
                        false));
                if (bestWeighted == null || detail.weighted().compareTo(bestWeighted) > 0) {
                    bestWeighted = detail.weighted();
                    bestIndex = i;
                }
            }
            if (bestIndex >= 0) {
                ComparisonView.QuoteComparison winner = comparisons.get(bestIndex);
                comparisons.set(bestIndex, new ComparisonView.QuoteComparison(winner.supplierCode(),
                        winner.supplierName(), winner.unitPrice(), winner.leadTimeDays(), winner.validUntil(),
                        winner.score(), winner.onTimeRate(), winner.qualityRate(), true));
            }
            comparisons.sort(Comparator
                    .comparing((ComparisonView.QuoteComparison c) -> new BigDecimal(c.score())).reversed()
                    .thenComparing(ComparisonView.QuoteComparison::supplierCode));
            items.add(new ComparisonView.ItemComparison(
                    prLine == null ? null : prLine.getItemCode(),
                    prLine == null ? null : prLine.getItemName(),
                    rfqLine.getQty(), bestPrice, comparisons));
        }
        return new ComparisonView(rfqId, items, null);
    }

    // ------------------------------------------------------------------ 定标

    @Transactional
    public RfqView award(Long rfqId, AwardRequest request) {
        ScRfq rfq = requireRfq(rfqId);
        if (RfqStatus.CLOSED.equals(rfq.getStatus())) {
            throw new BizException(ErrorCode.PR_STATUS_INVALID, "询价单已关闭，不能再定标", null);
        }
        ComparisonView comparison = buildComparison(rfqId);
        Map<String, ComparisonView.ItemComparison> byItemCode = comparison.items().stream()
                .filter(i -> i.itemCode() != null)
                .collect(Collectors.toMap(ComparisonView.ItemComparison::itemCode, i -> i, (a, b) -> a));

        Set<String> seen = new HashSet<>();
        for (AwardRequest.Selection selection : request.selections()) {
            String itemCode = selection.itemCode() == null ? "" : selection.itemCode().strip();
            ComparisonView.ItemComparison item = byItemCode.get(itemCode);
            if (item == null) {
                throw new BizException(ErrorCode.ITEM_NOT_IN_RFQ, "物料不在询价范围内：" + itemCode, null);
            }
            if (!seen.add(itemCode)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "同一物料重复定标：" + itemCode, null);
            }
            String supplierCode = selection.supplierCode() == null ? "" : selection.supplierCode().strip();
            ComparisonView.QuoteComparison chosen = item.quotes().stream()
                    .filter(q -> supplierCode.equals(q.supplierCode()))
                    .findFirst()
                    .orElseThrow(() -> new BizException(ErrorCode.NO_VALID_QUOTE,
                            "该供应商没有物料 " + itemCode + " 的有效报价"));
            PrLine prLine = prLineRepository.findByPrIdOrderByLineNoAsc(rfq.getPrId()).stream()
                    .filter(l -> itemCode.equals(l.getItemCode())).findFirst()
                    .orElseThrow(() -> new BizException(ErrorCode.ITEM_NOT_IN_RFQ, "物料不在询价范围内：" + itemCode, null));

            ScAward award = awardRepository.findByRfqIdAndItemId(rfqId, prLine.getItemId()).orElseGet(ScAward::new);
            boolean isNew = award.getId() == null;
            award.setRfqId(rfqId);
            award.setItemId(prLine.getItemId());
            award.setSupplierCode(supplierCode);
            award.setUnitPrice(chosen.unitPrice());
            award.setScore(new BigDecimal(chosen.score()));
            award.setReason(selection.reason() == null || selection.reason().isBlank() ? null : selection.reason().strip());
            award.setDecidedBy(isBlank(selection.decidedBy()) ? "system" : selection.decidedBy().strip());
            if (isNew) {
                award.setCreatedAt(LocalDateTime.now());
                award.setCreatedBy(award.getDecidedBy());
            }
            awardRepository.save(award);
        }

        long awarded = awardRepository.findByRfqIdOrderByItemIdAsc(rfqId).size();
        long total = rfqLineRepository.findByRfqIdOrderByLineNoAsc(rfqId).size();
        if (awarded >= total) {
            rfq.setStatus(RfqStatus.CLOSED);
            rfqRepository.save(rfq);
        }
        return detail(rfqId);
    }

    // ------------------------------------------------------------------ 关闭

    @Transactional
    public RfqView close(Long rfqId) {
        ScRfq rfq = requireRfq(rfqId);
        if (RfqStatus.CLOSED.equals(rfq.getStatus())) {
            throw new BizException(ErrorCode.PR_STATUS_INVALID, "询价单已关闭，无需重复关闭",
                    Map.of("currentStatus", rfq.getStatus()));
        }
        rfq.setStatus(RfqStatus.CLOSED);
        rfqRepository.save(rfq);
        return detail(rfqId);
    }

    // ------------------------------------------------------------------ 内部

    private Specification<ScRfq> filter(Long prId, String status, String keyword) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (prId != null) {
                predicates.add(cb.equal(root.get("prId"), prId));
            }
            if (status != null && !status.isBlank()) {
                predicates.add(cb.equal(root.get("status"), status.strip().toUpperCase()));
            }
            if (keyword != null && !keyword.isBlank()) {
                predicates.add(cb.like(cb.lower(root.get("no")),
                        "%" + keyword.strip().toLowerCase() + "%"));
            }
            return predicates.isEmpty() ? cb.conjunction() : cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private ScRfq requireRfq(Long id) {
        return rfqRepository.findById(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "询价单不存在：" + id, null));
    }

    private List<String> normalizeSuppliers(List<String> raw) {
        Set<String> codes = new LinkedHashSet<>();
        for (String code : raw) {
            if (code == null || code.isBlank()) {
                continue;
            }
            codes.add(code.strip());
        }
        if (codes.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "受邀供应商不能为空", null);
        }
        for (String code : codes) {
            SupplierView supplier = mdmService.supplier(code);
            if (!Boolean.TRUE.equals(supplier.enabled())) {
                throw new BizException(ErrorCode.SUPPLIER_DISABLED, "供应商已停用：" + code, null);
            }
        }
        return new ArrayList<>(codes);
    }

    private Map<String, String> supplierNames(List<String> codes) {
        Map<String, String> names = new HashMap<>();
        for (String code : new HashSet<>(codes)) {
            names.put(code, mdmService.supplier(code).name());
        }
        return names;
    }

    private int effectiveLead(ScQuote quote, Map<String, Integer> cache) {
        if (quote.getLeadTimeDays() != null && quote.getLeadTimeDays() > 0) {
            return quote.getLeadTimeDays();
        }
        return cache.computeIfAbsent(quote.getSupplierCode(), code -> {
            Integer lead = mdmService.supplier(code).leadTimeDays();
            return lead == null ? 0 : lead;
        });
    }

    private RfqView.QuoteView toQuoteView(ScQuote quote, Map<String, String> nameByCode,
                                          Map<String, String> itemNameByCode) {
        List<RfqView.QuoteLineView> lines = quoteLineRepository.findByQuoteIdOrderByItemCodeAsc(quote.getId()).stream()
                .map(line -> new RfqView.QuoteLineView(line.getItemCode(),
                        itemNameByCode.get(line.getItemCode()),
                        line.getUnitPrice(), line.getQty(), line.getAmount(), line.getLeadTimeDays()))
                .toList();
        return new RfqView.QuoteView(quote.getId(), quote.getSupplierCode(),
                nameByCode.get(quote.getSupplierCode()), quote.getStatus(), quote.getValidUntil(),
                quote.getLeadTimeDays(), quote.getTotalAmount(), quote.getSource(), lines);
    }

    private static String rateText(BigDecimal rate) {
        return rate == null ? "0" : rate.stripTrailingZeros().toPlainString();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** deadline 宽松解析：日期、本地时间、带时区三种写法都接，统一落东八区。 */
    static LocalDateTime parseDeadline(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.strip();
        try {
            if (text.length() == 10) {
                return LocalDate.parse(text).atTime(23, 59, 59);
            }
            if (text.endsWith("Z") || text.matches(".*[+-]\\d{2}:?\\d{2}$")) {
                return OffsetDateTime.parse(text).atZoneSameInstant(ZONE).toLocalDateTime();
            }
            return LocalDateTime.parse(text.length() > 19 ? text.substring(0, 19) : text);
        } catch (DateTimeParseException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "deadline 格式不合法：" + raw, null);
        }
    }

}
