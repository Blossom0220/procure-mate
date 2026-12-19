package com.procuremate.ai.api;

import com.procuremate.ai.api.dto.AiHealth;
import com.procuremate.ai.api.dto.AnomalyExplainRequest;
import com.procuremate.ai.api.dto.AnomalyExplainView;
import com.procuremate.ai.api.dto.ChatRequest;
import com.procuremate.ai.api.dto.ConversationDetail;
import com.procuremate.ai.api.dto.ConversationView;
import com.procuremate.ai.api.dto.DedupeRequest;
import com.procuremate.ai.api.dto.DedupeView;
import com.procuremate.ai.api.dto.PrDraftRequest;
import com.procuremate.ai.api.dto.PrDraftView;
import com.procuremate.ai.api.dto.RecommendRequest;
import com.procuremate.ai.api.dto.WeeklyReportRequest;
import com.procuremate.ai.api.dto.WeeklyReportView;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.config.ModelKey;
import com.procuremate.ai.service.AiChatService;
import com.procuremate.ai.service.AnomalyExplainService;
import com.procuremate.ai.service.AiGate;
import com.procuremate.ai.service.ItemDedupeService;
import com.procuremate.ai.service.PrDraftService;
import com.procuremate.ai.service.SourcingRecommendService;
import com.procuremate.ai.service.WeeklyReportService;
import com.procuremate.sourcing.api.dto.ComparisonView;
import com.procuremate.common.api.Result;
import com.procuremate.common.security.CurrentUser;
import com.procuremate.common.security.RequireRole;
import com.procuremate.common.security.Roles;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/**
 * AI 对话端点（docs/03 3.11）。
 *
 * <p>除 {@code /ai/chat} 是 {@code text/event-stream} 外，其余都走统一 {@link Result}。
 * 鉴权：整个 {@code /ai/**} 已在 {@code SecurityConfig} 里要求登录，这里
 * {@link CurrentUser#id()} 直接取；取不到说明是免登录白名单误放，理应 10002。
 */
@RestController
@RequestMapping("/ai")
public class AiController {

    private final AiChatService chatService;
    private final AiGate gate;
    private final PrDraftService prDraftService;
    private final ItemDedupeService itemDedupeService;
    private final SourcingRecommendService sourcingRecommendService;
    private final AnomalyExplainService anomalyExplainService;
    private final WeeklyReportService weeklyReportService;
    private final AiProperties properties;
    private final ModelKey modelKey;

    public AiController(AiChatService chatService,
                        AiGate gate,
                        PrDraftService prDraftService,
                        ItemDedupeService itemDedupeService,
                         SourcingRecommendService sourcingRecommendService,
                         AnomalyExplainService anomalyExplainService,
                         WeeklyReportService weeklyReportService,
                         @Qualifier("aiProperties") AiProperties properties,
                        ModelKey modelKey) {
        this.chatService = chatService;
        this.gate = gate;
        this.prDraftService = prDraftService;
        this.itemDedupeService = itemDedupeService;
        this.sourcingRecommendService = sourcingRecommendService;
        this.anomalyExplainService = anomalyExplainService;
        this.weeklyReportService = weeklyReportService;
        this.properties = properties;
        this.modelKey = modelKey;
    }

    /** 健康检查：让端到端脚本一眼看出"真关了"还是"Key 是占位符"。 */
    @GetMapping("/health")
    public Result<AiHealth> health() {
        AiProperties.Limits limits = properties.getLimits();
        return Result.ok(new AiHealth(
                properties.getFeature().isEnabled(),
                modelKey.configured(),
                properties.getModelName(),
                "in=" + properties.getPricing().getInputPer1k()
                        + ",out=" + properties.getPricing().getOutputPer1k(),
                limits.getMaxInputChars(),
                limits.getMaxToolCalls(),
                limits.getMaxConcurrentPerUser(),
                limits.getDailyCalls(),
                limits.getTimeoutMs()));
    }

    /** 会话列表。 */
    @GetMapping("/conversations")
    public Result<List<ConversationView>> conversations() {
        return Result.ok(chatService.conversations(CurrentUser.id()));
    }

    /** 会话详情。 */
    @GetMapping("/conversations/{id}")
    public Result<ConversationDetail> conversation(@PathVariable Long id) {
        return Result.ok(chatService.conversation(CurrentUser.id(), id));
    }

    /** 删除会话。 */
    @DeleteMapping("/conversations/{id}")
    public Result<Void> deleteConversation(@PathVariable Long id) {
        chatService.deleteConversation(CurrentUser.id(), id);
        return Result.ok();
    }

    /**
     * 一问一答（SSE）。
     *
     * <p>{@code produces = text/event-stream} 必须写在映射上，否则浏览器按普通
     * JSON 处理，前端读不到流。
     */
    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@Valid @RequestBody ChatRequest request) {
        Long userId = CurrentUser.id();
        if (userId == null) {
            throw new com.procuremate.common.error.BizException(
                    com.procuremate.common.error.ErrorCode.UNAUTHORIZED);
        }
        return chatService.chat(userId, request);
    }

    /** 闸门状态（只读，给运维与端到端脚本看熔断是否打开）。 */
    @GetMapping("/gate")
    public Result<java.util.Map<String, Object>> gate() {
        return Result.ok(java.util.Map.of(
                "circuitOpen", gate.isCircuitOpen(),
                "enabled", properties.getFeature().isEnabled()));
    }

    /**
     * 自然语言建申请（docs/03 3.11 {@code POST /ai/pr/draft}，T3.1）。
     *
     * <p>只出草稿、**不落库**：落库走 {@code POST /pr/requisitions}，由前端把草稿
     * 填进表单后提交（{@code source=AI}）。这样"AI 填错一行"只是改个输入框，
     * 不会在库里留下一条要作废的单据。
     */
    @PostMapping("/pr/draft")
    public Result<PrDraftView> prDraft(@Valid @RequestBody PrDraftRequest request) {
        return Result.ok(prDraftService.draft(request.text()));
    }

    /**
     * 物料语义去重（docs/03 3.11 {@code POST /ai/items/dedupe}，T3.2）。
     *
     * <p>只给建议、**不改主数据**：真正的合并/停用走 {@code /mdm/items} 的人工操作。
     * AI 判 SAME 只说明"看起来是同一物料"，最终是否合并要人承担后果。
     */
    @PostMapping("/items/dedupe")
    public Result<DedupeView> dedupe(@Valid @RequestBody DedupeRequest request) {
        return Result.ok(itemDedupeService.dedupe(request));
    }

    /**
     * 比价推荐（docs/03 3.11 {@code POST /ai/sourcing/recommend}，T5.2）。
     *
     * <p>规则先算加权分定下推荐供应商，模型只写理由与风险；模型不可用、未配 Key
     * 或两次输出不合规时降级为规则结论 + 模板文案（不抛错）。
     */
    @PostMapping("/sourcing/recommend")
    public Result<ComparisonView.AiRecommendation> sourcingRecommend(
            @Valid @RequestBody RecommendRequest request) {
        return Result.ok(sourcingRecommendService.recommend(request.rfqId()));
    }

    /**
     * 异常解释（docs/03 3.11 {@code POST /ai/anomaly/explain}，T5.3）。
     *
     * <p>异常判定与事实数字由规则引擎算出，模型只写业务解释与跟进动作；
     * 非异常直接返回 {@code 无异常}，未配 Key 或模型失败降级为规则模板。
     */
    @PostMapping("/anomaly/explain")
    public Result<AnomalyExplainView> anomalyExplain(
            @Valid @RequestBody AnomalyExplainRequest request) {
        return Result.ok(anomalyExplainService.explain(request.type(), request.refId()));
    }

    /**
     * 采购周报（docs/03 3.11 {@code POST /ai/report/weekly}，T5.4）。
     *
     * <p>统计数字由系统直查数据库算好，模型只把事实组织成可渲染的 Markdown；
     * 未配 Key 或模型失败时降级为规则模板，{@code stats} 永取系统结果。
     */
    @PostMapping("/report/weekly")
    public Result<WeeklyReportView> weeklyReport(@Valid @RequestBody WeeklyReportRequest request) {
        return Result.ok(weeklyReportService.report(request.from(), request.to()));
    }

    /**
     * 重建物料向量（运维接口）。
     *
     * <p>日常无需调用：首次去重会自动懒回填，主数据增删也会被
     * {@code ensureVectors} 发现。只有"换了 embedding 模型"或"怀疑向量脏了"时才手动点。
     */
    @PostMapping("/items/vectors/rebuild")
    @RequireRole(Roles.ADMIN)
    public Result<java.util.Map<String, Object>> rebuildItemVectors() {
        return Result.ok(java.util.Map.of("indexed", itemDedupeService.rebuildVectors()));
    }
}
