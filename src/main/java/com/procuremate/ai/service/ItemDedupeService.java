package com.procuremate.ai.service;

import com.procuremate.ai.AiScene;
import com.procuremate.ai.api.dto.DedupeRequest;
import com.procuremate.ai.api.dto.DedupeView;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.config.ModelKey;
import com.procuremate.ai.config.PromptLoader;
import com.procuremate.ai.config.TokenMeterAdvisor;
import com.procuremate.ai.domain.AiCallLog;
import com.procuremate.ai.infra.ItemVectorStore;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.common.security.CurrentUser;
import com.procuremate.common.web.TraceIdFilter;
import com.procuremate.kb.embedding.EmbeddingPort;
import com.procuremate.mdm.domain.MdmItem;
import com.procuremate.mdm.infra.MdmItemRepository;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 物料语义去重（S3 / T3.2，接口 {@code POST /ai/items/dedupe}）。
 *
 * <p>两段式，刻意把"便宜且确定"的部分放在前面：
 * <ol>
 *   <li><b>向量召回</b>：把 {@code 名称 + 规格} 向量化，在 {@code vec_item} 里取余弦 Top5。
 *       这一步在本地就能判定"字面几乎一样"，模型只是对这几条做语义裁决；</li>
 *   <li><b>模型裁决</b>：把输入与 5 个候选一起给模型，要求逐条给
 *       {@code SAME|SUBSTITUTE|DIFFERENT} 与一句理由。</li>
 * </ol>
 *
 * <p>为什么不让模型"直接看全表"：主数据 200 条时可以把表塞进上下文，上万条就不行；
 * 而且每次去重都全量喂提示词，成本与延迟都随主数据线性增长。向量召回把成本钉死在
 * O(log n) 检索 + 5 条上下文。
 *
 * <p>降级策略（docs/04 4.8"AI 不可用不阻断业务"）：
 * <ul>
 *   <li>向量化不可用（无 Key 且未开 local-hash）→ 返回空候选 + {@code degraded=true}，
 *       让调用方知道"没查过"，而不是"查过且没有相似物料"；</li>
 *   <li>模型不可用或解析失败 → 仍返回 Top5 与相似度，{@code verdict=null} +
 *       {@code degraded=true}。人工看着相似度自己判断，比整个接口 500 有用。</li>
 * </ul>
 */
@Slf4j
@Service
public class ItemDedupeService {

    /** 召回条数：docs/04 4.5 要求"取 Top5 让模型逐个判定"。 */
    private static final int TOP_K = 5;

    /** 只接受这三种裁决，模型吐别的值一律置 null（不猜）。 */
    private static final Set<String> VERDICTS = Set.of("SAME", "SUBSTITUTE", "DIFFERENT");

    private static final String RETRY_HINT = "\n\n请严格只输出 JSON 对象，形如 "
            + "{\"candidates\":[{\"itemCode\":\"...\",\"verdict\":\"SAME\",\"reason\":\"...\"}]}";

    private final ItemVectorStore vectorStore;
    private final EmbeddingPort embedding;
    private final MdmItemRepository itemRepository;
    private final PromptLoader promptLoader;
    private final ChatClient chatClient;
    private final TokenMeterAdvisor meter;
    private final AiGate gate;
    private final AiProperties properties;
    private final ModelKey modelKey;

    /** 相似度下限：低于它的候选不进上下文，避免把"毫无关系"的物料拿给模型判。 */
    private final double minSimilarity;

    public ItemDedupeService(ItemVectorStore vectorStore,
                             EmbeddingPort embedding,
                             MdmItemRepository itemRepository,
                             PromptLoader promptLoader,
                             @Qualifier("chatClient") ChatClient chatClient,
                             TokenMeterAdvisor meter,
                             AiGate gate,
                             @Qualifier("aiProperties") AiProperties properties,
                             ModelKey modelKey,
                             @Value("${ai.dedupe.min-similarity:0.25}") double minSimilarity) {
        this.vectorStore = vectorStore;
        this.embedding = embedding;
        this.itemRepository = itemRepository;
        this.promptLoader = promptLoader;
        this.chatClient = chatClient;
        this.meter = meter;
        this.gate = gate;
        this.properties = properties;
        this.modelKey = modelKey;
        this.minSimilarity = minSimilarity;
    }

    /**
     * 去重主入口。
     *
     * <p>闸门包在最外层，且在任何 IO 之前——限流的意义就是省下这次调用。
     */
    public DedupeView dedupe(DedupeRequest request) {
        String name = request.name().strip();
        String spec = request.spec() == null ? "" : request.spec().strip();
        String text = spec.isEmpty() ? name : name + " " + spec;
        long startedAt = System.currentTimeMillis();
        try (AiGate.Lease lease = gate.enter(CurrentUser.id(), AiScene.ITEM_DEDUPE, text)) {
            if (!embedding.available()) {
                log.debug("向量化未启用，物料去重降级为空结果: name={}", name);
                return new DedupeView(name, spec, List.of(), true);
            }
            List<ItemVectorStore.Hit> hits = recall(text);
            if (hits.isEmpty()) {
                return new DedupeView(name, spec, List.of(), false);
            }
            List<DedupeView.Candidate> byScore = toCandidates(hits);
            if (byScore.isEmpty()) {
                return new DedupeView(name, spec, List.of(), false);
            }
            if (!modelKey.configured()) {
                return new DedupeView(name, spec, byScore, true);
            }
            return new DedupeView(name, spec, judge(name, spec, byScore, startedAt), false);
        }
    }

    /**
     * 重建物料向量，返回写入条数。
     *
     * <p>整表重建而不是增量：主数据变更入口分散（导入脚本、后台改规格、启停用），
     * 逐个挂钩子容易漏；200 条物料全量重算在毫秒级，运维接口"点了就一致"更可靠。
     */
    @Transactional
    public int rebuildVectors() {
        if (!embedding.available()) {
            throw new BizException(ErrorCode.INDEX_FAILED, "向量化未启用，无法重建物料向量", null);
        }
        List<MdmItem> items = itemRepository.findAll();
        List<ItemVectorStore.Row> rows = new ArrayList<>(items.size());
        for (MdmItem item : items) {
            rows.add(new ItemVectorStore.Row(item.getId(), embedding.embed(itemText(item))));
        }
        vectorStore.clear();
        vectorStore.upsertAll(rows);
        log.info("物料向量重建完成: {} 条", rows.size());
        return rows.size();
    }

    // ---------------------------------------------------------------- 召回

    /**
     * 首次去重时自动灌一次向量。
     *
     * <p>懒回填而不是启动时预灌：启动阶段连 PG、调 embedding 都会拖慢"应用起来"这件事，
     * 而多数会话根本用不到去重。判据用"条数是否等于主数据条数"，主数据增删后自动补。
     */
    private synchronized void ensureVectors() {
        if (!embedding.available()) {
            return;
        }
        long total = itemRepository.count();
        int indexed = vectorStore.count();
        if (indexed == total) {
            return;
        }
        log.info("物料向量与主数据不一致（indexed={}, total={}），执行懒回填", indexed, total);
        rebuildVectors();
    }

    private List<ItemVectorStore.Hit> recall(String text) {
        ensureVectors();
        List<ItemVectorStore.Hit> hits = vectorStore.search(embedding.embed(text), TOP_K);
        return hits.stream().filter(hit -> hit.similarity() >= minSimilarity).toList();
    }

    /** 召回结果补名称/规格/单位（{@code vec_item} 只存 id 与向量，不重复存主数据）。 */
    private List<DedupeView.Candidate> toCandidates(List<ItemVectorStore.Hit> hits) {
        Map<Long, MdmItem> items = itemRepository.findAllById(
                        hits.stream().map(ItemVectorStore.Hit::itemId).toList())
                .stream()
                .collect(Collectors.toMap(MdmItem::getId, Function.identity(), (a, b) -> a));
        List<DedupeView.Candidate> candidates = new ArrayList<>(hits.size());
        for (ItemVectorStore.Hit hit : hits) {
            MdmItem item = items.get(hit.itemId());
            if (item == null) {
                // 主数据已删但向量还在：本次跳过，下次 ensureVectors 会整表重建收口。
                continue;
            }
            candidates.add(new DedupeView.Candidate(
                    item.getCode(),
                    item.getName(),
                    item.getSpec(),
                    item.getUnit(),
                    BigDecimal.valueOf(hit.similarity()).setScale(4, RoundingMode.HALF_UP),
                    null,
                    null));
        }
        return candidates;
    }

    // ---------------------------------------------------------------- 模型裁决

    /**
     * 让模型对候选逐条裁决。
     *
     * <p>失败重试一次的原因是结构化输出偶发返回带 markdown 代码块的 JSON；仍失败就降级，
     * 不把 {@code 90003} 抛给前端——去重是辅助功能，给出相似度列表已经够人工判断。
     */
    private List<DedupeView.Candidate> judge(String name, String spec,
                                             List<DedupeView.Candidate> byScore, long startedAt) {
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        AiCallLog logRow = meter.newLog(traceId, AiScene.ITEM_DEDUPE.name(), properties.getModelName());
        String userMessage = userMessage(name, spec, byScore);
        RuntimeException lastError = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            String message = attempt == 0 ? userMessage : userMessage + RETRY_HINT;
            try {
                DedupeModel model = chatClient.prompt()
                        .system(promptLoader.get(AiScene.ITEM_DEDUPE))
                        .user(message)
                        .advisors(a -> a.param(TokenMeterAdvisor.CTX_LOG, logRow))
                        .call()
                        .entity(DedupeModel.class);
                if (model != null && model.candidates() != null) {
                    logRow.setLatencyMs(elapsed(startedAt));
                    meter.save(logRow);
                    return merge(byScore, model.candidates());
                }
                lastError = new IllegalStateException("模型返回空对象");
            } catch (RuntimeException e) {
                lastError = e;
                log.warn("ITEM_DEDUPE 模型调用失败（第 {} 次）: {}", attempt + 1, e.toString());
            }
        }
        log.warn("ITEM_DEDUPE 两次尝试均失败，降级为相似度列表: {}",
                lastError == null ? "模型返回空对象" : lastError.toString());
        meter.recordFailure(logRow, ErrorCode.AI_PARSE_FAILED.code(), elapsed(startedAt));
        return byScore;
    }

    private String userMessage(String name, String spec, List<DedupeView.Candidate> byScore) {
        StringBuilder sb = new StringBuilder();
        sb.append("输入物料：\n");
        sb.append("- 名称：").append(name).append('\n');
        sb.append("- 规格：").append(spec.isEmpty() ? "（未提供）" : spec).append('\n');
        sb.append('\n').append("候选物料（按字面相似度降序）：\n");
        for (DedupeView.Candidate candidate : byScore) {
            sb.append("- itemCode=").append(candidate.itemCode())
                    .append(", 名称=").append(candidate.itemName())
                    .append(", 规格=").append(candidate.spec() == null ? "（无）" : candidate.spec())
                    .append(", 单位=").append(candidate.unit() == null ? "（无）" : candidate.unit())
                    .append(", 相似度=").append(candidate.similarity())
                    .append('\n');
        }
        sb.append('\n').append("请逐条给出 verdict 与 reason。");
        return sb.toString();
    }

    /**
     * 把模型裁决合并回候选列表。
     *
     * <p>三个防御点：模型可能漏几条（保留 null）、可能编造 input 里没有的编码（丢弃）、
     * 可能给非法 verdict（置 null）。顺序始终按相似度，不按模型返回顺序——前端要稳定排序。
     */
    private List<DedupeView.Candidate> merge(List<DedupeView.Candidate> byScore,
                                             List<DedupeModel.Candidate> judged) {
        Map<String, DedupeModel.Candidate> index = new java.util.HashMap<>();
        Set<String> known = new HashSet<>();
        byScore.forEach(candidate -> known.add(candidate.itemCode()));
        for (DedupeModel.Candidate item : judged) {
            if (item == null || item.itemCode() == null) {
                continue;
            }
            if (!known.contains(item.itemCode())) {
                log.warn("ITEM_DEDUPE 模型返回了输入中不存在的编码，已丢弃: {}", item.itemCode());
                continue;
            }
            index.put(item.itemCode(), item);
        }
        List<DedupeView.Candidate> merged = new ArrayList<>(byScore.size());
        for (DedupeView.Candidate candidate : byScore) {
            DedupeModel.Candidate verdict = index.get(candidate.itemCode());
            merged.add(new DedupeView.Candidate(
                    candidate.itemCode(),
                    candidate.itemName(),
                    candidate.spec(),
                    candidate.unit(),
                    candidate.similarity(),
                    normalizeVerdict(verdict == null ? null : verdict.verdict()),
                    verdict == null || verdict.reason() == null ? null : verdict.reason().strip()));
        }
        return merged;
    }

    private static String normalizeVerdict(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String upper = raw.strip().toUpperCase();
        return VERDICTS.contains(upper) ? upper : null;
    }

    /** 物料向量文本：名称 + 规格。编码不参与——编码是给系统用的，模型看的是语义。 */
    private static String itemText(MdmItem item) {
        String spec = item.getSpec() == null ? "" : item.getSpec();
        return spec.isEmpty() ? item.getName() : item.getName() + " " + spec;
    }

    private static int elapsed(long startedAt) {
        return (int) (System.currentTimeMillis() - startedAt);
    }

    /** 模型结构化输出载体（字段名与提示词约定一致）。 */
    public record DedupeModel(List<Candidate> candidates) {

        public record Candidate(String itemCode, String verdict, String reason) {
        }
    }
}
