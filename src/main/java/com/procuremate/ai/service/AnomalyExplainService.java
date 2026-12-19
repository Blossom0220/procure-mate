package com.procuremate.ai.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.procuremate.ai.AiScene;
import com.procuremate.ai.api.dto.AnomalyExplainView;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.config.ModelKey;
import com.procuremate.ai.config.PromptLoader;
import com.procuremate.ai.config.TokenMeterAdvisor;
import com.procuremate.ai.domain.AiCallLog;
import com.procuremate.common.api.Money;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.common.security.CurrentUser;
import com.procuremate.common.web.TraceIdFilter;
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
import com.procuremate.po.infra.PoLineRepository;
import com.procuremate.po.infra.PoOrderRepository;
import com.procuremate.settlement.api.dto.MatchDiffView;
import com.procuremate.settlement.domain.MatchResult;
import com.procuremate.settlement.domain.StInvoice;
import com.procuremate.settlement.domain.StMatchResult;
import com.procuremate.settlement.infra.StInvoiceRepository;
import com.procuremate.settlement.infra.StMatchResultRepository;
import com.procuremate.sourcing.domain.ScQuote;
import com.procuremate.sourcing.domain.ScQuoteLine;
import com.procuremate.sourcing.infra.ScQuoteLineRepository;
import com.procuremate.sourcing.infra.ScQuoteRepository;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 异常解释（docs/03 3.11 {@code POST /ai/anomaly/explain}，docs/04 S-5，T5.3）。
 *
 * <p>核心约束：<b>异常判定与所有事实数字由规则引擎算好，模型只负责业务语言解释与跟进动作</b>。
 * 模型返回的任何数字/结论都不采纳，响应里的 {@code facts} 永远取规则结果。
 *
 * <p>降级语义：
 * <ul>
 *   <li>非异常（未过阈值）→ 直接返回 {@code summary="无异常"}，不调模型、不写调用日志；</li>
 *   <li>未配置 Key → 返回规则模板化的解释与建议，不调模型；</li>
 *   <li>模型两次失败或输出缺字段 → 降级为规则模板，不抛错。</li>
 * </ul>
 *
 * <p>{@code refId} 口径（docs 未定义，记录在 DECISIONS）：{@code DELAY} 取采购订单 id；
 * {@code PRICE_DEVIATION} 取该供应商的报价单 id；{@code MATCH_DIFF} 取发票 id（读其最近一条匹配结果）。
 */
@Slf4j
@Service
public class AnomalyExplainService {

    public static final String TYPE_DELAY = "DELAY";
    public static final String TYPE_PRICE_DEVIATION = "PRICE_DEVIATION";
    public static final String TYPE_MATCH_DIFF = "MATCH_DIFF";

    /** 交期延误阈值（天）：docs/04 S-5「PO 交期延误 > 3 天」。 */
    private static final int DELAY_THRESHOLD_DAYS = 3;

    /** 报价偏离阈值（%）：docs/04 S-5「报价偏离历史均价 ±15%」。 */
    private static final BigDecimal PRICE_DEVIATION_PCT = BigDecimal.valueOf(15);

    /** 价格统计取近 12 个月成交。 */
    private static final int PRICE_STATS_MONTHS = 12;

    /** 输出清洗上限：docs/04 规定 possibleCauses / suggestedActions 均最多 3 条。 */
    private static final int MAX_ITEMS = 3;

    private static final String RETRY_PARSE_HINT =
            "上一次输出不是合法的异常解释（缺少 summary、possibleCauses 或 suggestedActions），请严格只输出 JSON 对象。";
    private static final String RETRY_CALL_HINT =
            "上一次调用失败，请重新输出完整 JSON 对象。";

    private final PoOrderRepository poOrderRepository;
    private final PoLineRepository poLineRepository;
    private final IbReceiptRepository receiptRepository;
    private final IbReceiptLineRepository receiptLineRepository;
    private final ScQuoteRepository quoteRepository;
    private final ScQuoteLineRepository quoteLineRepository;
    private final StInvoiceRepository invoiceRepository;
    private final StMatchResultRepository matchResultRepository;
    private final MdmService mdmService;
    private final PromptLoader promptLoader;
    private final ChatClient chatClient;
    private final TokenMeterAdvisor meter;
    private final AiGate gate;
    private final AiProperties properties;
    private final ModelKey modelKey;
    private final ObjectMapper objectMapper;

    public AnomalyExplainService(PoOrderRepository poOrderRepository,
                                 PoLineRepository poLineRepository,
                                 IbReceiptRepository receiptRepository,
                                 IbReceiptLineRepository receiptLineRepository,
                                 ScQuoteRepository quoteRepository,
                                 ScQuoteLineRepository quoteLineRepository,
                                 StInvoiceRepository invoiceRepository,
                                 StMatchResultRepository matchResultRepository,
                                 MdmService mdmService,
                                 PromptLoader promptLoader,
                                 ChatClient chatClient,
                                 TokenMeterAdvisor meter,
                                 AiGate gate,
                                 @Qualifier("aiProperties") AiProperties properties,
                                 ModelKey modelKey,
                                 ObjectMapper objectMapper) {
        this.poOrderRepository = poOrderRepository;
        this.poLineRepository = poLineRepository;
        this.receiptRepository = receiptRepository;
        this.receiptLineRepository = receiptLineRepository;
        this.quoteRepository = quoteRepository;
        this.quoteLineRepository = quoteLineRepository;
        this.invoiceRepository = invoiceRepository;
        this.matchResultRepository = matchResultRepository;
        this.mdmService = mdmService;
        this.promptLoader = promptLoader;
        this.chatClient = chatClient;
        this.meter = meter;
        this.gate = gate;
        this.properties = properties;
        this.modelKey = modelKey;
        this.objectMapper = objectMapper;
    }

    /** {@code POST /ai/anomaly/explain} 主入口。 */
    public AnomalyExplainView explain(String typeRaw, Long refId) {
        String type = normalizeType(typeRaw);
        if (refId == null || refId <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "refId 必须为正数", null);
        }
        long startedAt = System.currentTimeMillis();
        try (AiGate.Lease ignored = gate.enter(CurrentUser.id(), AiScene.ANOMALY_EXPLAIN,
                "异常解释 type=" + type + " refId=" + refId)) {
            return doExplain(type, refId, startedAt);
        }
    }

    private AnomalyExplainView doExplain(String type, Long refId, long startedAt) {
        RuleResult rule = switch (type) {
            case TYPE_DELAY -> evaluateDelay(refId);
            case TYPE_PRICE_DEVIATION -> evaluatePriceDeviation(refId);
            default -> evaluateMatchDiff(refId);
        };
        if (!rule.anomaly()) {
            return new AnomalyExplainView("无异常", List.of(), List.of(), rule.facts());
        }
        if (!modelKey.configured()) {
            log.info("B15c 模型未配置，返回规则异常解释: type={}, refId={}", type, refId);
            return new AnomalyExplainView(
                    rule.fallbackSummary(), rule.fallbackCauses(), rule.fallbackActions(), rule.facts());
        }

        String baseUserMessage = userMessage(type, rule);
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        AiCallLog logRow = meter.newLog(traceId, AiScene.ANOMALY_EXPLAIN.name(), properties.getModelName());

        RuntimeException lastError = null;
        String retryHint = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            String message = retryHint == null ? baseUserMessage : baseUserMessage + "\n" + retryHint;
            try {
                AnomalyModel model = chatClient.prompt()
                        .system(promptLoader.get(AiScene.ANOMALY_EXPLAIN))
                        .user(message)
                        .advisors(a -> a.param(TokenMeterAdvisor.CTX_LOG, logRow))
                        .call()
                        .entity(AnomalyModel.class);
                if (model == null || isBlank(model.summary())) {
                    retryHint = RETRY_PARSE_HINT;
                    continue;
                }
                List<String> causes = cleanList(model.possibleCauses());
                List<String> actions = cleanList(model.suggestedActions());
                if (causes.isEmpty() || actions.isEmpty()) {
                    retryHint = RETRY_PARSE_HINT;
                    continue;
                }
                logRow.setLatencyMs(elapsed(startedAt));
                meter.save(logRow);
                return new AnomalyExplainView(model.summary().strip(), causes, actions, rule.facts());
            } catch (RuntimeException e) {
                lastError = e;
                retryHint = RETRY_CALL_HINT;
                log.warn("B15c 异常解释模型调用失败（尝试 {}）: type={}, refId={}, err={}",
                        attempt + 1, type, refId, e.toString());
            }
        }

        int latency = elapsed(startedAt);
        meter.recordFailure(logRow, ErrorCode.AI_PARSE_FAILED.code(), latency);
        log.warn("B15c 异常解释模型两次失败，降级为规则模板结论: type={}, refId={}, err={}",
                type, refId, lastError == null ? "输出缺少字段" : lastError.toString());
        return new AnomalyExplainView(
                rule.fallbackSummary(), rule.fallbackCauses(), rule.fallbackActions(), rule.facts());
    }

    private static String normalizeType(String typeRaw) {
        if (typeRaw == null || typeRaw.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "type 不能为空", null);
        }
        String type = typeRaw.strip().toUpperCase(Locale.ROOT);
        if (!TYPE_DELAY.equals(type) && !TYPE_PRICE_DEVIATION.equals(type) && !TYPE_MATCH_DIFF.equals(type)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "type 仅支持 DELAY / PRICE_DEVIATION / MATCH_DIFF", null);
        }
        return type;
    }

    // ------------------------------------------------------------------ DELAY

    private RuleResult evaluateDelay(Long poId) {
        PoOrder order = poOrderRepository.findById(poId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "采购订单不存在：" + poId, null));
        List<PoLine> lines = poLineRepository.findByPoIdOrderByLineNoAsc(poId);
        LocalDate fallbackDate = fallbackExpectDate(order);
        Map<Long, LocalDate> arrivals = latestArrivalDates(poId);
        LocalDate today = LocalDate.now();

        long delayDays = 0;
        int affected = 0;
        List<Map<String, Object>> lineFacts = new ArrayList<>();
        for (PoLine line : lines) {
            LocalDate expect = line.getExpectDate() != null ? line.getExpectDate() : fallbackDate;
            BigDecimal qty = nullSafe(line.getQty());
            BigDecimal received = nullSafe(line.getReceivedQty());
            boolean fullyReceived = received.signum() > 0 && received.compareTo(qty) >= 0;
            LocalDate arrival = arrivals.get(line.getId());
            LocalDate actual = fullyReceived && arrival != null ? arrival : today;
            long delay = expect == null ? 0 : Math.max(0, ChronoUnit.DAYS.between(expect, actual));
            if (delay > DELAY_THRESHOLD_DAYS) {
                affected++;
            }
            delayDays = Math.max(delayDays, delay);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemCode", line.getItemCode());
            row.put("expectDate", expect == null ? null : expect.toString());
            row.put("actualDate", actual.toString());
            row.put("delayDays", delay);
            row.put("qty", amountText(qty));
            row.put("receivedQty", amountText(received));
            lineFacts.add(row);
        }

        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("poId", order.getId());
        facts.put("poNo", order.getNo());
        facts.put("supplierCode", order.getSupplierCode());
        facts.put("delayDays", delayDays);
        facts.put("affectedLines", affected);
        facts.put("thresholdDays", DELAY_THRESHOLD_DAYS);
        facts.put("lines", lineFacts);

        Map<String, Object> history = new LinkedHashMap<>();
        Object supplierScore = safeSupplierScore(order.getSupplierCode());
        if (supplierScore != null) {
            history.put("supplierScore", supplierScore);
        }

        boolean anomaly = delayDays > DELAY_THRESHOLD_DAYS;
        String summary = "采购订单 " + order.getNo() + " 交期延误 " + delayDays
                + " 天，影响 " + affected + " 行明细。";
        List<String> causes = List.of("供应商排产或交付能力不足", "物流运输或清关环节延误");
        List<String> actions = List.of("联系供应商确认最新交付计划并书面确认", "评估启用备选供应商或调整需求计划");
        return new RuleResult(anomaly, facts, history, summary, causes, actions);
    }

    private LocalDate fallbackExpectDate(PoOrder order) {
        if (order.getOrderDate() == null) {
            return null;
        }
        Integer leadTime = null;
        try {
            SupplierView supplier = mdmService.supplier(order.getSupplierCode());
            if (supplier != null) {
                leadTime = supplier.leadTimeDays();
            }
        } catch (RuntimeException e) {
            log.debug("B15c 读取供应商交期失败（退回订单日期）: code={}, err={}", order.getSupplierCode(), e.toString());
        }
        return order.getOrderDate().plusDays(leadTime == null ? 0 : leadTime);
    }

    /** 每个 PO 行已过账收货的最晚到货日（按行聚合，未收满的行不参与）。 */
    private Map<Long, LocalDate> latestArrivalDates(Long poId) {
        List<IbReceipt> receipts = receiptRepository.findByPoIdAndStatus(poId, ReceiptStatus.POSTED);
        if (receipts == null || receipts.isEmpty()) {
            return Map.of();
        }
        Map<Long, IbReceipt> byId = new HashMap<>();
        for (IbReceipt receipt : receipts) {
            byId.put(receipt.getId(), receipt);
        }
        List<IbReceiptLine> receiptLines = receiptLineRepository
                .findByReceiptIdInOrderByReceiptIdAscLineNoAsc(new ArrayList<>(byId.keySet()));
        Map<Long, LocalDate> result = new HashMap<>();
        for (IbReceiptLine line : receiptLines) {
            IbReceipt receipt = byId.get(line.getReceiptId());
            if (receipt == null || receipt.getReceivedAt() == null || line.getPoLineId() == null) {
                continue;
            }
            LocalDate date = receipt.getReceivedAt().toLocalDate();
            result.merge(line.getPoLineId(), date, (a, b) -> a.isAfter(b) ? a : b);
        }
        return result;
    }

    // ------------------------------------------------------------------ PRICE_DEVIATION

    private RuleResult evaluatePriceDeviation(Long quoteId) {
        ScQuote quote = quoteRepository.findById(quoteId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "报价单不存在：" + quoteId, null));
        List<ScQuoteLine> lines = quoteLineRepository.findByQuoteIdOrderByItemCodeAsc(quoteId);

        BigDecimal maxAbsDeviation = BigDecimal.ZERO;
        int affected = 0;
        List<Map<String, Object>> lineFacts = new ArrayList<>();
        List<Map<String, Object>> priceHistory = new ArrayList<>();
        for (ScQuoteLine line : lines) {
            BigDecimal unitPrice = nullSafe(line.getUnitPrice());
            PriceStats stats = safePriceStats(line.getItemCode());
            BigDecimal avg = stats == null ? null : stats.avgPrice();
            long samples = stats == null ? 0 : stats.sampleCount();
            BigDecimal deviation = null;
            boolean exceeds = false;
            if (avg != null && avg.signum() > 0 && samples > 0) {
                deviation = unitPrice.subtract(avg)
                        .divide(avg, 6, RoundingMode.HALF_UP)
                        .multiply(BigDecimal.valueOf(100))
                        .setScale(2, RoundingMode.HALF_UP);
                exceeds = deviation.abs().compareTo(PRICE_DEVIATION_PCT) > 0;
                if (exceeds) {
                    affected++;
                    if (deviation.abs().compareTo(maxAbsDeviation) > 0) {
                        maxAbsDeviation = deviation.abs();
                    }
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemCode", line.getItemCode());
            row.put("unitPrice", amountText(unitPrice));
            row.put("avgPrice", avg == null ? null : amountText(avg));
            row.put("sampleCount", samples);
            row.put("deviationPct", deviation == null ? null : deviation.toPlainString());
            row.put("exceeded", exceeds);
            lineFacts.add(row);
            if (stats != null) {
                Map<String, Object> historyRow = new LinkedHashMap<>();
                historyRow.put("itemCode", line.getItemCode());
                historyRow.put("months", PRICE_STATS_MONTHS);
                historyRow.put("avgPrice", amountText(stats.avgPrice()));
                historyRow.put("minPrice", amountText(stats.minPrice()));
                historyRow.put("maxPrice", amountText(stats.maxPrice()));
                historyRow.put("lastPrice", amountText(stats.lastPrice()));
                historyRow.put("lastOrderDate", stats.lastOrderDate() == null ? null : stats.lastOrderDate().toString());
                historyRow.put("sampleCount", samples);
                priceHistory.add(historyRow);
            }
        }

        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("quoteId", quote.getId());
        facts.put("rfqId", quote.getRfqId());
        facts.put("supplierCode", quote.getSupplierCode());
        facts.put("deviationPct", maxAbsDeviation.setScale(2, RoundingMode.HALF_UP).toPlainString());
        facts.put("affectedLines", affected);
        facts.put("thresholdPct", PRICE_DEVIATION_PCT.intValue());
        facts.put("lines", lineFacts);

        Map<String, Object> history = new LinkedHashMap<>();
        history.put("priceStats", priceHistory);
        Object supplierScore = safeSupplierScore(quote.getSupplierCode());
        if (supplierScore != null) {
            history.put("supplierScore", supplierScore);
        }

        boolean anomaly = affected > 0;
        String summary = "报价单（供应商 " + quote.getSupplierCode() + "）有 " + affected
                + " 行报价偏离近 " + PRICE_STATS_MONTHS + " 个月成交均价超过 "
                + PRICE_DEVIATION_PCT.intValue() + "%，最大偏离 " + maxAbsDeviation.toPlainString() + "%。";
        List<String> causes = List.of("原材料价格波动或规格升级导致报价偏离历史均价", "供应商报价策略或有效期设置异常");
        List<String> actions = List.of("要求供应商提供调价依据与有效期说明", "复核历史成交价并按需重新询价或议价");
        return new RuleResult(anomaly, facts, history, summary, causes, actions);
    }

    // ------------------------------------------------------------------ MATCH_DIFF

    private RuleResult evaluateMatchDiff(Long invoiceId) {
        StInvoice invoice = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "发票不存在：" + invoiceId, null));
        List<StMatchResult> results = matchResultRepository.findByInvoiceIdOrderByIdDesc(invoiceId);
        if (results == null || results.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "该发票尚无三单匹配记录：" + invoiceId, null);
        }
        StMatchResult latest = results.get(0);
        List<MatchDiffView> diffs = parseDiffs(latest.getDiffDetail());

        int affected = 0;
        BigDecimal amountGap = BigDecimal.ZERO;
        List<Map<String, Object>> lineFacts = new ArrayList<>();
        for (MatchDiffView diff : diffs) {
            BigDecimal diffQty = nullSafe(diff.diffQty());
            BigDecimal unitPrice = nullSafe(diff.unitPrice());
            if (diffQty.signum() != 0) {
                affected++;
            }
            amountGap = amountGap.add(Money.multiply(unitPrice, diffQty));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemCode", diff.itemCode());
            row.put("itemName", diff.itemName());
            row.put("poQty", amountText(diff.poQty()));
            row.put("grQty", amountText(diff.grQty()));
            row.put("invoicedQty", amountText(diff.invoicedQty()));
            row.put("diffQty", amountText(diffQty));
            row.put("unitPrice", amountText(unitPrice));
            lineFacts.add(row);
        }

        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("invoiceId", invoice.getId());
        facts.put("invoiceNo", isBlank(invoice.getInvoiceNo()) ? invoice.getNo() : invoice.getInvoiceNo());
        facts.put("poId", latest.getPoId());
        String poNo = poOrderRepository.findById(latest.getPoId()).map(PoOrder::getNo).orElse(null);
        if (poNo != null) {
            facts.put("poNo", poNo);
        }
        facts.put("result", latest.getResult().name());
        facts.put("affectedLines", affected);
        facts.put("amountGap", amountText(amountGap));
        facts.put("lines", lineFacts);

        Map<String, Object> history = new LinkedHashMap<>();
        List<Map<String, Object>> previousMatches = new ArrayList<>();
        for (int i = 1; i < results.size() && i <= 6; i++) {
            StMatchResult item = results.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("matchResultId", item.getId());
            row.put("result", item.getResult().name());
            row.put("createdAt", item.getCreatedAt() == null ? null : item.getCreatedAt().toString());
            previousMatches.add(row);
        }
        history.put("previousMatches", previousMatches);

        boolean anomaly = latest.getResult() != MatchResult.MATCHED;
        String invoiceNo = isBlank(invoice.getInvoiceNo()) ? invoice.getNo() : invoice.getInvoiceNo();
        String summary = "发票 " + invoiceNo + " 三单匹配结果为 " + latest.getResult().name()
                + "，有 " + affected + " 行差异。";
        List<String> causes = List.of("到货数量少于订单数量导致部分收货或短交", "开票金额与收货入库金额口径不一致");
        List<String> actions = List.of("核对到货与入库记录，确认未交数量及后续交付计划", "按合同与验收结果复核发票金额，必要时要求供应商重开发票");
        return new RuleResult(anomaly, facts, history, summary, causes, actions);
    }

    private List<MatchDiffView> parseDiffs(String json) {
        if (isBlank(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<MatchDiffView>>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("解析三单匹配差异明细失败", e);
        }
    }

    // ------------------------------------------------------------------ shared

    private String userMessage(String type, RuleResult rule) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("anomalyType", type);
        payload.put("facts", rule.facts());
        payload.put("history", rule.history());
        return "请解释以下已由规则引擎判定的采购异常，并给出可执行跟进动作。\n"
                + "facts 中的结论与数字均已由系统算好，请勿修改或重算；history 仅作同类历史参考。\n"
                + toJson(payload) + "\n"
                + "请严格按系统提示只输出 JSON 对象。";
    }

    private PriceStats safePriceStats(String itemCode) {
        if (isBlank(itemCode)) {
            return null;
        }
        try {
            return mdmService.priceStats(itemCode, PRICE_STATS_MONTHS);
        } catch (RuntimeException e) {
            log.debug("B15c 读取价格统计失败（按无历史处理）: itemCode={}, err={}", itemCode, e.toString());
            return null;
        }
    }

    private Object safeSupplierScore(String supplierCode) {
        if (isBlank(supplierCode)) {
            return null;
        }
        try {
            return mdmService.supplierScore(supplierCode);
        } catch (RuntimeException e) {
            log.debug("B15c 读取供应商绩效失败（不影响解释）: supplierCode={}, err={}", supplierCode, e.toString());
            return null;
        }
    }

    private static List<String> cleanList(List<String> values) {
        if (values == null) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String value : values) {
            if (value == null) {
                continue;
            }
            String text = value.strip();
            if (!text.isEmpty()) {
                result.add(text);
            }
            if (result.size() >= MAX_ITEMS) {
                break;
            }
        }
        return List.copyOf(result);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 序列化失败", e);
        }
    }

    private static String amountText(BigDecimal value) {
        return value == null ? "0.0000" : value.setScale(4, RoundingMode.HALF_UP).toPlainString();
    }

    private static BigDecimal nullSafe(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static int elapsed(long startedAt) {
        return (int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - startedAt);
    }

    /** 模型输出形状（只取三个字段；所有事实数字仍由规则结果提供）。 */
    public record AnomalyModel(String summary, List<String> possibleCauses, List<String> suggestedActions) {
    }

    private record RuleResult(boolean anomaly, Map<String, Object> facts, Map<String, Object> history,
                              String fallbackSummary, List<String> fallbackCauses, List<String> fallbackActions) {
    }
}
