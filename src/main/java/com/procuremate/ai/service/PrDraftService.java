package com.procuremate.ai.service;

import com.procuremate.ai.AiScene;
import com.procuremate.ai.api.dto.PrDraftView;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.config.ModelKey;
import com.procuremate.ai.config.PromptLoader;
import com.procuremate.ai.config.TokenMeterAdvisor;
import com.procuremate.ai.domain.AiCallLog;
import com.procuremate.ai.structured.PrDraftModel;
import com.procuremate.ai.structured.PrDraftParser;
import com.procuremate.ai.tool.ErpTools;
import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.common.security.CurrentUser;
import com.procuremate.mdm.api.dto.ItemView;
import com.procuremate.mdm.api.dto.PriceStats;
import com.procuremate.mdm.service.MdmService;
import com.procuremate.common.web.TraceIdFilter;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code PR_DRAFT} 场景编排（docs/04 4.5 S-1，T3.1）。
 *
 * <p>两条路径，优先级明确：
 * <ol>
 *   <li><b>模型路径</b>：配了真实 {@code AI_API_KEY} 时走这条。挂 {@code searchItem} 与
 *       {@code getPriceStats} 两个工具，让模型先补编码再取价，最后按 docs/04 4.7 用
 *       {@code .entity()} 拿结构化对象。解析失败重试一次（追加"请严格输出 JSON"），
 *       仍失败抛 {@code 90003}——**不静默降级成空草稿**，否则用户会以为模型读懂了。</li>
 *   <li><b>规则路径</b>：没配 Key 时走 {@code PrDraftParser}。这不是"假装 AI"，
 *       响应里的 {@code modelTrace.fallback=true} 会如实告诉前端这条草稿是规则给的。</li>
 * </ol>
 *
 * <p>为什么重试要改 user 消息而不是加一次 system：多数厂商对 system 位置敏感，
 * 追加到 user 末尾更稳；两次调用各自计量，失败只记一条日志。
 */
@Slf4j
@Service
public class PrDraftService {

    /** 本场景允许的工具（docs/04 4.5：searchItem 必须，getPriceStats 可选）。 */
    private static final Set<String> DRAFT_TOOLS = new LinkedHashSet<>(List.of("searchItem", "getPriceStats"));

    /** 重试时追加的纠偏指令（docs/04 4.7）。 */
    private static final String RETRY_HINT = "\n\n上次输出不符合 JSON 格式，请严格输出 JSON，不要任何解释文字。";

    /** 物料目录缓存时长：200 条主数据，一天里几乎不变，60 秒足够避免连续请求打库。 */
    private static final long CATALOG_TTL_MS = 60_000L;

    /** 中文日期 "12月31日"：模型偶尔只给月日不给年。 */
    private static final Pattern MONTH_DAY = Pattern.compile("(\\d{1,2})月(\\d{1,2})[日号]?");

    private final MdmService mdmService;
    private final AiGate gate;
    private final PromptLoader promptLoader;
    private final ModelKey modelKey;
    private final ChatClient chatClient;
    private final TokenMeterAdvisor meter;
    private final AiProperties properties;
    private final ErpTools erpTools;

    /** 物料目录缓存：{@code volatile} 足够——最坏情况是并发时多查一次库。 */
    private volatile List<PrDraftParser.CatalogItem> catalogCache = List.of();
    private volatile long catalogLoadedAt = 0L;

    public PrDraftService(MdmService mdmService,
                          AiGate gate,
                          PromptLoader promptLoader,
                          ModelKey modelKey,
                          @Qualifier("chatClient") ChatClient chatClient,
                          TokenMeterAdvisor meter,
                          @Qualifier("aiProperties") AiProperties properties,
                          ErpTools erpTools) {
        this.mdmService = mdmService;
        this.gate = gate;
        this.promptLoader = promptLoader;
        this.modelKey = modelKey;
        this.chatClient = chatClient;
        this.meter = meter;
        this.properties = properties;
        this.erpTools = erpTools;
    }

    /**
     * 把一句话变成未落库的申请草稿。
     *
     * <p>闸门包在最外层：关着、场景禁用、超长、超日限、并发超限都在这里挡住，
     * 且都在调模型之前——限流的意义就是省下这次调用。
     */
    public PrDraftView draft(String text) {
        Long userId = CurrentUser.id();
        long startedAt = System.currentTimeMillis();
        try (AiGate.Lease lease = gate.enter(userId, AiScene.PR_DRAFT, text)) {
            if (modelKey.configured()) {
                return viaModel(text, userId, startedAt);
            }
            return viaRules(text, startedAt);
        }
    }

    // ---------------------------------------------------------------- 模型路径

    private PrDraftView viaModel(String text, Long userId, long startedAt) {
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        AiCallLog logRow = meter.newLog(traceId, AiScene.PR_DRAFT.name(), properties.getModelName());
        ToolCallback[] tools = draftTools();
        RuntimeException lastError = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            String userMessage = attempt == 0 ? text : text + RETRY_HINT;
            try {
                PrDraftModel model = chatClient.prompt()
                        .system(promptLoader.get(AiScene.PR_DRAFT))
                        .user(userMessage)
                        .toolCallbacks(tools)
                        .advisors(a -> a.param(TokenMeterAdvisor.CTX_LOG, logRow))
                        .call()
                        .entity(PrDraftModel.class);
                if (model != null) {
                    logRow.setLatencyMs(elapsed(startedAt));
                    meter.save(logRow);
                    return toView(model, text, startedAt, false);
                }
                lastError = new IllegalStateException("模型返回空对象");
            } catch (RuntimeException e) {
                lastError = e;
                log.warn("PR_DRAFT 模型调用失败（第 {} 次）: {}", attempt + 1, e.toString());
            }
        }
        log.warn("PR_DRAFT 两次尝试均失败: {}", lastError == null ? "模型返回空对象" : lastError.toString());
        meter.recordFailure(logRow, ErrorCode.AI_PARSE_FAILED.code(), elapsed(startedAt));
        throw new BizException(ErrorCode.AI_PARSE_FAILED,
                "模型输出无法解析为申请草稿，请换一种说法或手动填写", null);
    }

    private ToolCallback[] draftTools() {
        return Arrays.stream(ToolCallbacks.from(erpTools))
                .filter(callback -> callback.getToolDefinition() != null
                        && DRAFT_TOOLS.contains(callback.getToolDefinition().name()))
                .toArray(ToolCallback[]::new);
    }

    /** 模型输出 → 对外视图。空编码的行保留（前端需要看到"这里有行但缺编码"）。 */
    private PrDraftView toView(PrDraftModel model, String text, long startedAt, boolean fallback) {
        Set<String> knownCodes = knownCodes();
        List<PrDraftView.DraftLine> lines = new ArrayList<>();
        List<String> needMoreInfo = new ArrayList<>();
        if (model.needMoreInfo() != null) {
            model.needMoreInfo().stream()
                    .filter(s -> s != null && !s.isBlank())
                    .forEach(needMoreInfo::add);
        }
        if (model.lines() != null) {
            for (PrDraftModel.DraftLine line : model.lines()) {
                if (line == null) {
                    continue;
                }
                String itemCode = blankToNull(line.itemCode());
                // 防幻觉：模型会编出格式完全正确的编码（CAP-0402-10UF-50V）。
                // 这里拿主数据核对，编出来的一律置空并要求人工选，绝不让假编码流到 PR 明细。
                if (itemCode != null && !knownCodes.isEmpty() && !knownCodes.contains(itemCode)) {
                    needMoreInfo.add("物料：" + itemCode + " 在主数据中不存在，请重新选择");
                    itemCode = null;
                }
                String qty = blankToNull(line.qty());
                if (qty != null && !isPositiveNumber(qty)) {
                    needMoreInfo.add("数量：" + qty + " 不是有效正数，请确认");
                    qty = null;
                }
                BigDecimal price = money(line.estPrice());
                if (price != null && price.signum() < 0) {
                    price = null;
                }
                lines.add(new PrDraftView.DraftLine(
                        itemCode,
                        blankToNull(line.itemName()),
                        qty,
                        blankToNull(line.unit()),
                        price,
                        line.confidence()));
            }
        }
        if (lines.isEmpty()) {
            needMoreInfo.add("未能识别物料，请手动填写");
        }
        return new PrDraftView(blankToNull(model.deptCode()), parseDate(model.expectDate()), lines,
                needMoreInfo, text, new PrDraftView.ModelTrace(DRAFT_TOOLS.size(), elapsed(startedAt), fallback));
    }

    /** 目录里的编码集合；目录为空（主数据不可用）时返回空集，调用方据此跳过校验。 */
    private Set<String> knownCodes() {
        Set<String> codes = new LinkedHashSet<>();
        for (PrDraftParser.CatalogItem item : catalog()) {
            if (item.code() != null) {
                codes.add(item.code());
            }
        }
        return codes;
    }

    private static boolean isPositiveNumber(String raw) {
        try {
            return new BigDecimal(raw).signum() > 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- 规则路径

    /**
     * 规则兜底：先解析，再给命中的物料补历史价。
     *
     * <p>价格用 {@code lastPrice}，没有则退 {@code avgPrice}——与 docs/04 4.5 "把 lastPrice
     * 或 avgPrice 填入 estPrice" 一致。查价失败不影响整条草稿，只是这一行没有预估价。
     */
    private PrDraftView viaRules(String text, long startedAt) {
        LocalDate today = LocalDate.now();
        PrDraftParser.Parsed parsed = PrDraftParser.parse(text, catalog(), today);
        int toolCalls = 0;
        List<PrDraftView.DraftLine> lines = new ArrayList<>();
        for (PrDraftParser.ParsedLine line : parsed.lines()) {
            BigDecimal price = null;
            if (line.itemCode() != null) {
                price = latestPrice(line.itemCode());
                if (price != null) {
                    toolCalls++;
                }
            }
            lines.add(new PrDraftView.DraftLine(line.itemCode(), line.itemName(), line.qty(),
                    line.unit(), price, line.confidence()));
        }
        List<String> needMoreInfo = parsed.needMoreInfo() == null ? List.of() : parsed.needMoreInfo();
        return new PrDraftView(parsed.deptCode(), parsed.expectDate(), lines, needMoreInfo, text,
                new PrDraftView.ModelTrace(toolCalls, elapsed(startedAt), true));
    }

    /** 目录：两页 100 条拉全量，带 60 秒缓存。 */
    private List<PrDraftParser.CatalogItem> catalog() {
        long now = System.currentTimeMillis();
        if (!catalogCache.isEmpty() && now - catalogLoadedAt < CATALOG_TTL_MS) {
            return catalogCache;
        }
        List<PrDraftParser.CatalogItem> items = new ArrayList<>(200);
        try {
            for (int page = 1; page <= 2; page++) {
                PageResult<ItemView> result = mdmService.items(null, null, true, new PageQuery(page, 100), null);
                for (ItemView view : result.items()) {
                    items.add(new PrDraftParser.CatalogItem(
                            view.code(), view.name(), view.spec(), view.unit()));
                }
            }
        } catch (RuntimeException e) {
            log.warn("加载物料目录失败，规则解析将只能识别编码: {}", e.toString());
            // 不复用旧缓存：主数据查询失败时给空目录，让响应明确落到 needMoreInfo
            return List.of();
        }
        catalogCache = List.copyOf(items);
        catalogLoadedAt = now;
        return catalogCache;
    }

    private BigDecimal latestPrice(String itemCode) {
        try {
            PriceStats stats = mdmService.priceStats(itemCode, 12);
            if (stats == null) {
                return null;
            }
            return stats.lastPrice() != null ? stats.lastPrice() : stats.avgPrice();
        } catch (RuntimeException e) {
            // 没有历史价（新物料）是正常情况，不记 warn 免得刷屏
            log.debug("取历史价失败: itemCode={}, err={}", itemCode, e.toString());
            return null;
        }
    }

    // ---------------------------------------------------------------- 小工具

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** 宽松日期：只认 {@code yyyy-MM-dd}（含带时间的写法），其余一律当没识别。 */
    private static LocalDate parseDate(String raw) {
        String value = blankToNull(raw);
        if (value == null) {
            return null;
        }
        String normalized = value.replace('/', '-').strip();
        if (normalized.length() >= 10) {
            try {
                return LocalDate.parse(normalized.substring(0, 10));
            } catch (RuntimeException ignored) {
                // 落到下面的中文月份写法
            }
        }
        Matcher monthDay = MONTH_DAY.matcher(normalized);
        if (monthDay.find()) {
            try {
                LocalDate candidate = LocalDate.of(LocalDate.now().getYear(),
                        Integer.parseInt(monthDay.group(1)), Integer.parseInt(monthDay.group(2)));
                return candidate.isBefore(LocalDate.now()) ? candidate.plusYears(1) : candidate;
            } catch (RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    /** 金额字符串 → 四位小数；非法值当没给。 */
    private static BigDecimal money(String raw) {
        String value = blankToNull(raw);
        if (value == null) {
            return null;
        }
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int elapsed(long startedAt) {
        return (int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - startedAt);
    }
}
