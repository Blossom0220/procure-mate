package com.procuremate.ai.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.procuremate.ai.AiScene;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.config.ModelKey;
import com.procuremate.ai.config.PromptLoader;
import com.procuremate.ai.config.TokenMeterAdvisor;
import com.procuremate.ai.domain.AiCallLog;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.common.security.CurrentUser;
import com.procuremate.common.web.TraceIdFilter;
import com.procuremate.mdm.service.MdmService;
import com.procuremate.sourcing.api.dto.ComparisonView;
import com.procuremate.sourcing.service.SourcingScore;
import com.procuremate.sourcing.service.SourcingService;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 比价推荐（docs/03 3.11 {@code POST /ai/sourcing/recommend}，T5.2）。
 *
 * <p>核心约束（docs/04 S-3）：<b>供应商由代码按加权分规则选出，模型只写理由与风险</b>；
 * 模型返回的 {@code supplierCode} 一律不采纳，不一致就丢弃并记录
 * {@code as_ai_call_log.detail}。加权分复用 {@link SourcingScore}，不另起一套口径。
 *
 * <p>降级语义：
 * <ul>
 *   <li>无可推荐数据（无报价/全部过期）→ 90007（HTTP 200）；</li>
 *   <li>未配置 Key → 直接返回规则最优 + 模板化理由/风险，不打模型；</li>
 *   <li>模型两次失败或输出缺字段 → 同样降级为规则结论，不抛错。</li>
 * </ul>
 *
 * <p>多物料询价时"推荐一个供应商"的口径：取全部有效报价中加权分最高者
 * （同分按供应商编码、物料编码、单价升序），记录在 DECISIONS。
 */
@Slf4j
@Service
public class SourcingRecommendService {

    private static final String RETRY_PARSE_HINT =
            "上一次输出不是合法的推荐结论（缺少 reason 或 risk），请严格只输出 JSON 对象。";
    private static final String RETRY_CALL_HINT =
            "上一次调用失败，请重新输出完整 JSON 对象。";

    private final SourcingService sourcingService;
    private final MdmService mdmService;
    private final PromptLoader promptLoader;
    private final ChatClient chatClient;
    private final TokenMeterAdvisor meter;
    private final AiGate gate;
    private final AiProperties properties;
    private final ModelKey modelKey;
    private final ObjectMapper objectMapper;

    public SourcingRecommendService(SourcingService sourcingService,
                                    MdmService mdmService,
                                    PromptLoader promptLoader,
                                    ChatClient chatClient,
                                    TokenMeterAdvisor meter,
                                    AiGate gate,
                                    @Qualifier("aiProperties") AiProperties properties,
                                    ModelKey modelKey,
                                    ObjectMapper objectMapper) {
        this.sourcingService = sourcingService;
        this.mdmService = mdmService;
        this.promptLoader = promptLoader;
        this.chatClient = chatClient;
        this.meter = meter;
        this.gate = gate;
        this.properties = properties;
        this.modelKey = modelKey;
        this.objectMapper = objectMapper;
    }

    /** {@code POST /ai/sourcing/recommend} 主入口。 */
    public ComparisonView.AiRecommendation recommend(Long rfqId) {
        if (rfqId == null || rfqId <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "rfqId 必须为正数", null);
        }
        long startedAt = System.currentTimeMillis();
        try (AiGate.Lease ignored = gate.enter(CurrentUser.id(), AiScene.SOURCING_RECOMMEND,
                "比价推荐 rfqId=" + rfqId)) {
            return doRecommend(rfqId, startedAt);
        }
    }

    private ComparisonView.AiRecommendation doRecommend(Long rfqId, long startedAt) {
        ComparisonView view = comparison(rfqId);
        Candidate rule = choose(view);
        BigDecimal onTimeRate = safeRate(rule.quote().onTimeRate());
        BigDecimal qualityRate = safeRate(rule.quote().qualityRate());
        ComparisonView.ScoreDetail scoreDetail = new ComparisonView.ScoreDetail(
                rule.detail().price(), rule.detail().delivery(),
                rule.detail().quality(), rule.detail().weighted());
        String fallbackReason = fallbackReason(rule, onTimeRate, qualityRate);
        String fallbackRisk = fallbackRisk(rule);

        if (!modelKey.configured()) {
            log.info("B15b 模型未配置，返回规则推荐: rfqId={}, supplier={}", rfqId, rule.quote().supplierCode());
            return new ComparisonView.AiRecommendation(
                    rule.quote().supplierCode(), fallbackReason, fallbackRisk, scoreDetail);
        }

        String baseUserMessage = userMessage(view, rule, onTimeRate, qualityRate, scoreDetail);
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        AiCallLog logRow = meter.newLog(traceId, AiScene.SOURCING_RECOMMEND.name(), properties.getModelName());

        RuntimeException lastError = null;
        boolean mismatch = false;
        String lastModelSupplier = null;
        String retryHint = null;

        for (int attempt = 0; attempt < 2; attempt++) {
            String message = retryHint == null ? baseUserMessage : baseUserMessage + "\n" + retryHint;
            try {
                RecommendModel model = chatClient.prompt()
                        .system(promptLoader.get(AiScene.SOURCING_RECOMMEND))
                        .user(message)
                        .advisors(a -> a.param(TokenMeterAdvisor.CTX_LOG, logRow))
                        .call()
                        .entity(RecommendModel.class);
                if (model == null || isBlank(model.reason()) || isBlank(model.risk())) {
                    retryHint = RETRY_PARSE_HINT;
                    continue;
                }
                String modelSupplier = model.supplierCode() == null ? "" : model.supplierCode().strip();
                if (!rule.quote().supplierCode().equals(modelSupplier)) {
                    mismatch = true;
                    lastModelSupplier = modelSupplier;
                    retryHint = "上一次输出 supplierCode="
                            + (modelSupplier.isEmpty() ? "（空）" : modelSupplier)
                            + " 与 recommendedSupplierCode 不一致；supplierCode 必须原样等于 "
                            + rule.quote().supplierCode() + "。";
                    log.warn("B15b 模型返回的 supplierCode 与规则不一致，丢弃并重试: rfqId={}, rule={}, model={}",
                            rfqId, rule.quote().supplierCode(), modelSupplier);
                    continue;
                }
                logRow.setLatencyMs(elapsed(startedAt));
                meter.save(logRow);
                return new ComparisonView.AiRecommendation(
                        rule.quote().supplierCode(), model.reason().strip(), model.risk().strip(), scoreDetail);
            } catch (RuntimeException e) {
                lastError = e;
                retryHint = RETRY_CALL_HINT;
                log.warn("B15b 模型调用失败（尝试 {}）: rfqId={}, err={}",
                        attempt + 1, rfqId, e.toString());
            }
        }

        int latency = elapsed(startedAt);
        if (mismatch) {
            logRow.setDetail(mismatchDetail(rule.quote().supplierCode(), lastModelSupplier));
        }
        if (lastError != null) {
            meter.recordFailure(logRow, ErrorCode.AI_PARSE_FAILED.code(), latency);
            log.warn("B15b 推荐模型两次失败，降级为规则推荐: rfqId={}, supplier={}, err={}",
                    rfqId, rule.quote().supplierCode(), lastError.toString());
        } else if (mismatch) {
            logRow.setLatencyMs(latency);
            meter.save(logRow);
            log.warn("B15b 模型两次返回不一致的 supplierCode，丢弃模型结论并降级: rfqId={}, rule={}, model={}",
                    rfqId, rule.quote().supplierCode(), lastModelSupplier);
        } else {
            meter.recordFailure(logRow, ErrorCode.AI_PARSE_FAILED.code(), latency);
            log.warn("B15b 推荐模型两次输出缺少字段，降级为规则推荐: rfqId={}", rfqId);
        }
        return new ComparisonView.AiRecommendation(
                rule.quote().supplierCode(), fallbackReason, fallbackRisk, scoreDetail);
    }

    private ComparisonView comparison(Long rfqId) {
        try {
            return sourcingService.comparison(rfqId);
        } catch (BizException e) {
            if (e.getErrorCode() == ErrorCode.NO_VALID_QUOTE) {
                throw new BizException(ErrorCode.AI_NO_DATA, "无有效报价，无法给出比价推荐", null);
            }
            throw e;
        }
    }

    /** 规则选优：全部有效报价中加权分最高；同分按 supplierCode、itemCode、unitPrice 升序。 */
    private Candidate choose(ComparisonView view) {
        Candidate best = null;
        for (ComparisonView.ItemComparison item : view.items()) {
            if (item.quotes() == null || item.quotes().isEmpty()) {
                continue;
            }
            int minLead = item.quotes().stream().mapToInt(SourcingRecommendService::leadOf).min().orElse(0);
            for (ComparisonView.QuoteComparison quote : item.quotes()) {
                int lead = leadOf(quote);
                SourcingScore.Detail detail = SourcingScore.score(
                        new SourcingScore.QuoteInput(quote.unitPrice(), lead,
                                safeRate(quote.onTimeRate()), safeRate(quote.qualityRate())),
                        item.bestPrice(), minLead);
                Candidate candidate = new Candidate(item, quote, lead, minLead, detail);
                if (best == null || better(candidate, best)) {
                    best = candidate;
                }
            }
        }
        if (best == null) {
            throw new BizException(ErrorCode.AI_NO_DATA, "无有效报价，无法给出比价推荐", null);
        }
        return best;
    }

    private static boolean better(Candidate a, Candidate b) {
        int cmp = a.detail().weighted().compareTo(b.detail().weighted());
        if (cmp != 0) {
            return cmp > 0;
        }
        cmp = nullSafe(a.quote().supplierCode()).compareTo(nullSafe(b.quote().supplierCode()));
        if (cmp != 0) {
            return cmp < 0;
        }
        cmp = nullSafe(a.item().itemCode()).compareTo(nullSafe(b.item().itemCode()));
        if (cmp != 0) {
            return cmp < 0;
        }
        return nullSafe(a.quote().unitPrice()).compareTo(nullSafe(b.quote().unitPrice())) < 0;
    }

    private String userMessage(ComparisonView view, Candidate rule, BigDecimal onTimeRate,
                               BigDecimal qualityRate, ComparisonView.ScoreDetail scoreDetail) {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("rfqId", view.rfqId());
        facts.put("recommendedSupplierCode", rule.quote().supplierCode());
        facts.put("recommendedSupplierName", rule.quote().supplierName());
        facts.put("itemCode", rule.item().itemCode());
        facts.put("itemName", rule.item().itemName());
        facts.put("qty", amountText(rule.item().qty()));
        facts.put("unitPrice", amountText(rule.quote().unitPrice()));
        facts.put("bestPrice", amountText(rule.item().bestPrice()));
        facts.put("leadTimeDays", rule.lead());
        facts.put("minLeadTimeDays", rule.minLead());
        facts.put("onTimeRate", rateText(onTimeRate));
        facts.put("qualityRate", rateText(qualityRate));
        Map<String, Object> scores = new LinkedHashMap<>();
        scores.put("price", scoreDetail.price());
        scores.put("delivery", scoreDetail.delivery());
        scores.put("quality", scoreDetail.quality());
        scores.put("weighted", scoreDetail.weighted());
        facts.put("scoreDetail", scores);
        facts.put("alternativeQuotes", alternativeQuotes(view));
        Object priceStats = safePriceStats(rule.item().itemCode());
        if (priceStats != null) {
            facts.put("priceStats", priceStats);
        }
        Object supplierScore = safeSupplierScore(rule.quote().supplierCode());
        if (supplierScore != null) {
            facts.put("supplierScore", supplierScore);
        }

        return "请为询价单 rfqId=" + view.rfqId() + " 给出供应商推荐结论。\n"
                + "系统已按加权分规则算出规则最优：recommendedSupplierCode="
                + rule.quote().supplierCode() + "。\n"
                + "以下事实已由系统算好，请只做解释，不要自行重算或改动：\n"
                + toJson(facts) + "\n"
                + "请严格按系统提示只输出 JSON 对象。";
    }

    private List<Map<String, Object>> alternativeQuotes(ComparisonView view) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (ComparisonView.ItemComparison item : view.items()) {
            for (ComparisonView.QuoteComparison q : item.quotes()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("itemCode", item.itemCode());
                row.put("supplierCode", q.supplierCode());
                row.put("supplierName", q.supplierName());
                row.put("unitPrice", amountText(q.unitPrice()));
                row.put("leadTimeDays", leadOf(q));
                row.put("onTimeRate", qualityRateOrZero(q.onTimeRate()));
                row.put("qualityRate", qualityRateOrZero(q.qualityRate()));
                row.put("weighted", q.score());
                row.put("isRecommended", q.isRecommended());
                result.add(row);
            }
        }
        return result;
    }

    private Object safePriceStats(String itemCode) {
        if (isBlank(itemCode)) {
            return null;
        }
        try {
            return mdmService.priceStats(itemCode, 12);
        } catch (RuntimeException e) {
            log.debug("B15b 读取价格统计失败（不影响推荐）: itemCode={}, err={}", itemCode, e.toString());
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
            log.debug("B15b 读取供应商绩效失败（不影响推荐）: supplierCode={}, err={}", supplierCode, e.toString());
            return null;
        }
    }

    private String fallbackReason(Candidate rule, BigDecimal onTimeRate, BigDecimal qualityRate) {
        BigDecimal unitPrice = rule.quote().unitPrice();
        BigDecimal bestPrice = rule.item().bestPrice();
        String pricePart = "该供应商在物料 " + display(rule.item().itemCode()) + " 的报价为 "
                + amountText(unitPrice) + " 元"
                + (unitPrice != null && bestPrice != null && unitPrice.compareTo(bestPrice) == 0
                ? "，为行内最低价" : "，行内最低价为 " + amountText(bestPrice) + " 元")
                + "；交期为 " + rule.lead() + " 天"
                + (rule.lead() == rule.minLead()
                ? "，为行内最短交期" : "，行内最短交期为 " + rule.minLead() + " 天") + "。";
        String perfPart = "近 12 个月准时率为 " + percentText(onTimeRate)
                + "、质量合格率为 " + percentText(qualityRate)
                + "，加权分 " + rule.detail().weighted().toPlainString() + " 分为有效报价中最高。";
        return pricePart + perfPart;
    }

    private String fallbackRisk(Candidate rule) {
        StringBuilder sb = new StringBuilder();
        BigDecimal unitPrice = rule.quote().unitPrice();
        BigDecimal bestPrice = rule.item().bestPrice();
        if (unitPrice != null && bestPrice != null && bestPrice.signum() > 0
                && unitPrice.compareTo(bestPrice) > 0) {
            BigDecimal pct = unitPrice.subtract(bestPrice)
                    .divide(bestPrice, 4, RoundingMode.HALF_UP)
                    .multiply(BigDecimal.valueOf(100))
                    .setScale(2, RoundingMode.HALF_UP);
            sb.append("单价高于行内最低价 ").append(pct.toPlainString()).append("%");
        }
        int leadGap = Math.max(0, rule.lead() - rule.minLead());
        if (leadGap > 0) {
            if (sb.length() > 0) {
                sb.append("，");
            }
            sb.append("交期比行内最短交期长 ").append(leadGap).append(" 天");
        }
        if (sb.length() == 0) {
            return "无";
        }
        return sb.append("，建议复核价格与交付排期。").toString();
    }

    private String mismatchDetail(String ruleSupplierCode, String modelSupplierCode) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("action", "DISCARDED_SUPPLIER_MISMATCH");
        detail.put("ruleSupplierCode", ruleSupplierCode);
        detail.put("modelSupplierCode", modelSupplierCode);
        detail.put("note", "模型返回的 supplierCode 与规则不一致，已丢弃模型结论，仅保留规则最优与模板化理由");
        try {
            return toJson(detail);
        } catch (RuntimeException e) {
            log.warn("B15b 写 ai_call_log.detail 失败: err={}", e.toString());
            return null;
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 序列化失败", e);
        }
    }

    private static int leadOf(ComparisonView.QuoteComparison quote) {
        return quote.leadTimeDays() == null ? 0 : quote.leadTimeDays();
    }

    private static BigDecimal safeRate(String value) {
        if (isBlank(value)) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(value.strip());
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private static String rateText(BigDecimal rate) {
        return (rate == null ? BigDecimal.ZERO : rate).setScale(4, RoundingMode.HALF_UP).toPlainString();
    }

    private static String qualityRateOrZero(String text) {
        return rateText(safeRate(text));
    }

    private static String percentText(BigDecimal rate) {
        return (rate == null ? BigDecimal.ZERO : rate)
                .multiply(BigDecimal.valueOf(100))
                .setScale(2, RoundingMode.HALF_UP).toPlainString() + "%";
    }

    private static String amountText(BigDecimal value) {
        return value == null ? "0.0000" : value.setScale(4, RoundingMode.HALF_UP).toPlainString();
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    private static BigDecimal nullSafe(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static String display(String value) {
        return isBlank(value) ? "该物料" : value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static int elapsed(long startedAt) {
        return (int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - startedAt);
    }

    /** 模型输出形状（只取三个字段；{@code supplierCode} 仅用于一致性校验，永不采纳）。 */
    public record RecommendModel(String supplierCode, String reason, String risk) {
    }

    private record Candidate(ComparisonView.ItemComparison item, ComparisonView.QuoteComparison quote,
                             int lead, int minLead, SourcingScore.Detail detail) {
    }
}
