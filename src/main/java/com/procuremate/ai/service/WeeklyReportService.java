package com.procuremate.ai.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.procuremate.ai.AiScene;
import com.procuremate.ai.api.dto.WeeklyReportView;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.config.ModelKey;
import com.procuremate.ai.config.PromptLoader;
import com.procuremate.ai.config.TokenMeterAdvisor;
import com.procuremate.ai.domain.AiCallLog;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.common.security.CurrentUser;
import com.procuremate.common.web.TraceIdFilter;
import com.procuremate.po.infra.PoOrderRepository;
import com.procuremate.pr.infra.PrRequisitionRepository;
import com.procuremate.settlement.domain.MatchResult;
import com.procuremate.settlement.infra.StMatchResultRepository;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 采购周报（docs/03 3.11 {@code POST /ai/report/weekly}，T5.4）。
 *
 * <p>核心约束：<b>统计数字由系统直查数据库算好，模型只负责把事实组织成可读的
 * Markdown 周报正文</b>；{@code stats} 永远取系统结果，模型只引用不得重算。
 *
 * <p>统计口径（docs 未细化，记录在 DECISIONS）：
 * <ul>
 *   <li>{@code prCount}：区间内新建的采购申请数（全部状态）；</li>
 *   <li>{@code poAmount}：区间内新建且非 {@code DRAFT/CANCELLED} 的采购订单金额合计，
 *       按 {@code docs/03} 3.11 示例输出 2 位小数字符串；</li>
 *   <li>{@code anomalyCount}：区间内产生的三单匹配差异记录数（{@code st_match_result}
 *       {@code result != MATCHED}），交期与报价偏离暂无持久化异常表，故本字段先只统计
 *       三单差异，属已知口径边界。</li>
 * </ul>
 *
 * <p>降级语义：
 * <ul>
 *   <li>未配置 Key → 直接返回规则模板 Markdown，不调模型、不写调用日志；</li>
 *   <li>模型两次失败或输出为空 → {@code recordFailure(90003)} 后降级为规则模板。</li>
 * </ul>
 */
@Slf4j
@Service
public class WeeklyReportService {

    private static final String RETRY_BLANK_HINT =
            "上一次输出为空，请重新按系统提示输出本周周报 Markdown 正文。";
    private static final String RETRY_CALL_HINT =
            "上一次调用失败，请重新输出完整本周周报 Markdown 正文。";

    private final PrRequisitionRepository requisitionRepository;
    private final PoOrderRepository poOrderRepository;
    private final StMatchResultRepository matchResultRepository;
    private final PromptLoader promptLoader;
    private final ChatClient chatClient;
    private final TokenMeterAdvisor meter;
    private final AiGate gate;
    private final AiProperties properties;
    private final ModelKey modelKey;
    private final ObjectMapper objectMapper;

    public WeeklyReportService(PrRequisitionRepository requisitionRepository,
                               PoOrderRepository poOrderRepository,
                               StMatchResultRepository matchResultRepository,
                               PromptLoader promptLoader,
                               ChatClient chatClient,
                               TokenMeterAdvisor meter,
                               AiGate gate,
                               @Qualifier("aiProperties") AiProperties properties,
                               ModelKey modelKey,
                               ObjectMapper objectMapper) {
        this.requisitionRepository = requisitionRepository;
        this.poOrderRepository = poOrderRepository;
        this.matchResultRepository = matchResultRepository;
        this.promptLoader = promptLoader;
        this.chatClient = chatClient;
        this.meter = meter;
        this.gate = gate;
        this.properties = properties;
        this.modelKey = modelKey;
        this.objectMapper = objectMapper;
    }

    /** {@code POST /ai/report/weekly} 主入口。 */
    public WeeklyReportView report(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "from 与 to 不能为空", null);
        }
        if (to.isBefore(from)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "to 不能早于 from", null);
        }
        long startedAt = System.currentTimeMillis();
        try (AiGate.Lease ignored = gate.enter(CurrentUser.id(), AiScene.WEEKLY_REPORT,
                "采购周报 from=" + from + " to=" + to)) {
            return doReport(from, to, startedAt);
        }
    }

    private WeeklyReportView doReport(LocalDate from, LocalDate to, long startedAt) {
        LocalDateTime fromTs = from.atStartOfDay();
        LocalDateTime toTs = to.plusDays(1).atStartOfDay();
        long prCount = requisitionRepository
                .countByCreatedAtGreaterThanEqualAndCreatedAtLessThan(fromTs, toTs);
        BigDecimal amount = poOrderRepository.sumEffectiveAmount(fromTs, toTs);
        if (amount == null) {
            amount = BigDecimal.ZERO;
        }
        String poAmount = amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
        long anomalyCount = matchResultRepository.countDiffs(MatchResult.MATCHED, fromTs, toTs);
        WeeklyReportView.Stats stats = new WeeklyReportView.Stats(prCount, poAmount, anomalyCount);
        String fallback = fallbackMarkdown(from, to, stats);

        if (!modelKey.configured()) {
            log.info("B15d 模型未配置，返回规则周报模板: from={}, to={}, prCount={}, pocount={}, anomalyCount={}",
                    from, to, stats.prCount(), stats.poAmount(), stats.anomalyCount());
            return new WeeklyReportView(fallback, stats);
        }

        String baseUserMessage = userMessage(from, to, stats);
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        AiCallLog logRow = meter.newLog(traceId, AiScene.WEEKLY_REPORT.name(), properties.getModelName());

        RuntimeException lastError = null;
        String retryHint = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            String message = retryHint == null ? baseUserMessage : baseUserMessage + "\n" + retryHint;
            try {
                String content = chatClient.prompt()
                        .system(promptLoader.get(AiScene.WEEKLY_REPORT))
                        .user(message)
                        .advisors(a -> a.param(TokenMeterAdvisor.CTX_LOG, logRow))
                        .call()
                        .content();
                String markdown = cleanMarkdown(content);
                if (markdown.isBlank()) {
                    retryHint = RETRY_BLANK_HINT;
                    continue;
                }
                logRow.setLatencyMs(elapsed(startedAt));
                meter.save(logRow);
                return new WeeklyReportView(markdown, stats);
            } catch (RuntimeException e) {
                lastError = e;
                retryHint = RETRY_CALL_HINT;
                log.warn("B15d 周报模型调用失败（尝试 {}）: from={}, to={}, err={}",
                        attempt + 1, from, to, e.toString());
            }
        }

        int latency = elapsed(startedAt);
        meter.recordFailure(logRow, ErrorCode.AI_PARSE_FAILED.code(), latency);
        log.warn("B15d 周报模型两次失败或输出为空，降级为规则模板: from={}, to={}, err={}",
                from, to, lastError == null ? "输出为空" : lastError.toString());
        return new WeeklyReportView(fallback, stats);
    }

    private String userMessage(LocalDate from, LocalDate to, WeeklyReportView.Stats stats) {
        Map<String, Object> period = new LinkedHashMap<>();
        period.put("from", from.toString());
        period.put("to", to.toString());
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("period", period);
        facts.put("stats", stats);
        return "请根据以下系统统计事实撰写本周采购周报。\n"
                + "所有数字只能引用 stats 中的值，不要自行重算、不要补算或编造任何数字与日期。\n"
                + toJson(facts) + "\n"
                + "请严格按系统提示只输出 Markdown 正文，不要输出代码围栏或 JSON。";
    }

    private String fallbackMarkdown(LocalDate from, LocalDate to, WeeklyReportView.Stats stats) {
        StringBuilder sb = new StringBuilder();
        sb.append("## 本周采购概览（").append(from).append(" 至 ").append(to).append("）\n");
        sb.append("- 新增采购申请：").append(stats.prCount()).append(" 单\n");
        sb.append("- 采购订单金额：").append(stats.poAmount()).append(" 元（不含草稿与已取消订单）\n");
        sb.append("- 三单匹配差异记录：").append(stats.anomalyCount()).append(" 条\n\n");
        sb.append("## 重点订单\n- 本周无相关数据\n\n");
        sb.append("## 异常与风险\n");
        if (stats.anomalyCount() > 0) {
            sb.append("- 三单匹配差异记录 ").append(stats.anomalyCount()).append(" 条，建议逐单复核。\n\n");
        } else {
            sb.append("- 本周无相关数据\n\n");
        }
        sb.append("## 下周关注\n- 跟进未完成收货的采购订单与三单差异处理\n");
        return sb.toString().strip();
    }

    /** 去掉模型偶尔包裹的 ```markdown 代码围栏，返回可直接渲染的正文。 */
    private static String cleanMarkdown(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.strip();
        if (text.startsWith("```")) {
            int firstNewline = text.indexOf('\n');
            if (firstNewline > 0) {
                text = text.substring(firstNewline + 1).strip();
                if (text.endsWith("```")) {
                    text = text.substring(0, text.length() - 3).strip();
                }
            }
        }
        return text;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 序列化失败", e);
        }
    }

    private static int elapsed(long startedAt) {
        return (int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - startedAt);
    }
}
