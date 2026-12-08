package com.procuremate.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.procuremate.ai.AiScene;
import com.procuremate.ai.eval.EvalCase;
import com.procuremate.ai.eval.EvalCaseRepository;
import com.procuremate.ai.eval.EvalCategory;
import com.procuremate.ai.eval.EvalReport;
import com.procuremate.ai.eval.EvalRouter;
import com.procuremate.kb.api.dto.KbSearchRequest;
import com.procuremate.kb.api.dto.KbSearchResponse;
import com.procuremate.kb.embedding.EmbeddingPort;
import com.procuremate.kb.service.KbService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * golden set 自动评测（T6.1）。
 *
 * <p>设计要点：
 * <ul>
 *   <li><b>分层可跑</b>：TOOL/SCENE 用确定性规则（{@link EvalRouter}），KB 用真实检索，
 *       三类都不需要模型；只有 STRUCT 需要真实 {@code AI_API_KEY}，没配就标 SKIP 而不是 FAIL——
 *       把"没测"当成"没通过"会让通过率失去意义。</li>
 *   <li><b>报告落盘</b>：Markdown 写 {@code target/ai-eval-report.md}，路径与 {@code docs/08}
 *       T6.1 的 DoD 一致，CI 里可以直接当产物收走。</li>
 *   <li><b>不写库</b>：评测只读 golden set 与检索索引，不改任何业务表，可以随便重放。</li>
 * </ul>
 */
@Service
public class AiEvalService {

    private static final Logger log = LoggerFactory.getLogger(AiEvalService.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** KB 类用例的召回条数：固定 20，与 {@code ai.rag.top-k} 默认值一致，避免阈值漂移。 */
    private static final int KB_TOP_K = 20;

    private final EvalCaseRepository caseRepository;
    private final KbService kbService;
    private final EmbeddingPort embeddingPort;
    private final ObjectMapper objectMapper;
    private final String apiKey;
    private final Path reportPath;

    public AiEvalService(EvalCaseRepository caseRepository,
                         KbService kbService,
                         EmbeddingPort embeddingPort,
                         ObjectMapper objectMapper,
                         @Value("${spring.ai.openai.api-key:}") String apiKey,
                         @Value("${ai.eval.report-path:target/ai-eval-report.md}") String reportPath) {
        this.caseRepository = caseRepository;
        this.kbService = kbService;
        this.embeddingPort = embeddingPort;
        this.objectMapper = objectMapper;
        this.apiKey = apiKey;
        this.reportPath = Path.of(reportPath);
    }

    /** 模型是否已配置真实 Key（占位符不算）。 */
    public boolean modelConfigured() {
        return apiKey != null && !apiKey.isBlank() && !apiKey.contains("placeholder");
    }

    /**
     * 跑一批评测。
     *
     * @param category 只跑某一类；{@code null} 表示全跑
     */
    public EvalReport run(EvalCategory category) {
        long start = System.currentTimeMillis();
        List<EvalCase> cases = caseRepository.findAllByOrderByCaseNoAsc().stream()
                .filter(c -> category == null || category == categoryOf(c))
                .toList();

        List<EvalReport.Item> items = new ArrayList<>(cases.size());
        int passed = 0;
        int failed = 0;
        int skipped = 0;
        for (EvalCase evalCase : cases) {
            EvalReport.Item item = evaluate(evalCase);
            items.add(item);
            switch (item.status()) {
                case PASS -> passed++;
                case FAIL -> failed++;
                case SKIP -> skipped++;
            }
        }
        long took = System.currentTimeMillis() - start;
        EvalReport report = new EvalReport(LocalDateTime.now().format(STAMP), took,
                items.size(), passed, failed, skipped, items);
        writeReport(report);
        log.info("AI 评测完成: category={}, total={}, pass={}, fail={}, skip={}, took={}ms",
                category, items.size(), passed, failed, skipped, took);
        return report;
    }

    private EvalReport.Item evaluate(EvalCase evalCase) {
        EvalCategory category = categoryOf(evalCase);
        String question = evalCase.getInputText();
        try {
            return switch (category) {
                case TOOL -> evalTool(evalCase, question);
                case SCENE -> evalScene(evalCase, question);
                case KB -> evalKb(evalCase, question);
                case STRUCT -> evalStruct(evalCase, question);
            };
        } catch (RuntimeException e) {
            // 单条用例炸掉不能中断整批：报错本身就是结果的一部分
            return new EvalReport.Item(evalCase.getCaseNo(), category.name(), question,
                    expectedText(evalCase), "-", EvalReport.Status.FAIL, "异常: " + e.getMessage());
        }
    }

    private EvalReport.Item evalTool(EvalCase evalCase, String question) {
        String expected = expectedField(evalCase, "tool");
        String actual = EvalRouter.routeTool(question);
        boolean ok = expected != null && expected.equals(actual);
        return new EvalReport.Item(evalCase.getCaseNo(), "TOOL", question, expected, actual,
                ok ? EvalReport.Status.PASS : EvalReport.Status.FAIL,
                ok ? "规则路由命中" : "规则路由未命中");
    }

    private EvalReport.Item evalScene(EvalCase evalCase, String question) {
        String expected = expectedField(evalCase, "scene");
        AiScene actualScene = EvalRouter.routeScene(question);
        String actual = actualScene == null ? "(未识别)" : actualScene.name();
        boolean ok = expected != null && expected.equals(actual);
        return new EvalReport.Item(evalCase.getCaseNo(), "SCENE", question, expected, actual,
                ok ? EvalReport.Status.PASS : EvalReport.Status.FAIL,
                ok ? "场景识别命中" : "场景识别未命中");
    }

    private EvalReport.Item evalKb(EvalCase evalCase, String question) {
        String expectedDoc = expectedField(evalCase, "doc");
        if (!embeddingPort.available()) {
            return new EvalReport.Item(evalCase.getCaseNo(), "KB", question, expectedDoc, "-",
                    EvalReport.Status.SKIP, "向量化未启用（ai.embedding.provider=disabled），无法检索");
        }
        KbSearchResponse response = kbService.search(new KbSearchRequest(question, KB_TOP_K, null));
        List<KbSearchResponse.Hit> hits = response == null || response.hits() == null
                ? List.of() : response.hits();
        // 命中判据用"包含"而不是"相等"：标题里带书名号/副标题时全等太脆
        String firstHit = hits.isEmpty() ? "(无命中)" : hits.get(0).title();
        boolean ok = expectedDoc != null && hits.stream()
                .anyMatch(hit -> hit.title() != null && hit.title().contains(expectedDoc));
        return new EvalReport.Item(evalCase.getCaseNo(), "KB", question, expectedDoc, firstHit,
                ok ? EvalReport.Status.PASS : EvalReport.Status.FAIL,
                ok ? "召回命中（共 " + hits.size() + " 条）" : "top" + KB_TOP_K + " 内未召回，共 " + hits.size() + " 条");
    }

    private EvalReport.Item evalStruct(EvalCase evalCase, String question) {
        String expectedFields = expectedField(evalCase, "fields");
        if (!modelConfigured()) {
            return new EvalReport.Item(evalCase.getCaseNo(), "STRUCT", question,
                    "字段 " + expectedFields, "-", EvalReport.Status.SKIP,
                    "未配置真实 AI_API_KEY，结构化输出无法评测");
        }
        // 有真实 Key 时这里应当真的跑一次结构化调用；当前实现只标记"可评但未接入"，
        // 避免在没有 Key 的环境里假装跑过。接入方式见 docs/10 10.10 遗留项。
        return new EvalReport.Item(evalCase.getCaseNo(), "STRUCT", question,
                "字段 " + expectedFields, "-", EvalReport.Status.FAIL,
                "模型已配置但 STRUCT 评测尚未接入结构化调用");
    }

    private EvalCategory categoryOf(EvalCase evalCase) {
        String tags = evalCase.getTags();
        if (tags == null || tags.isBlank()) {
            return EvalCategory.SCENE;
        }
        try {
            JsonNode node = objectMapper.readTree(tags);
            if (node.isArray() && !node.isEmpty()) {
                EvalCategory parsed = EvalCategory.of(node.get(0).asText());
                if (parsed != null) {
                    return parsed;
                }
            }
        } catch (IOException e) {
            log.warn("用例 {} 的 tags 不是合法 JSON: {}", evalCase.getCaseNo(), tags);
        }
        return EvalCategory.SCENE;
    }

    private String expectedField(EvalCase evalCase, String field) {
        try {
            JsonNode node = objectMapper.readTree(evalCase.getExpected());
            JsonNode value = node.get(field);
            return value == null ? null : value.asText();
        } catch (IOException e) {
            return null;
        }
    }

    private String expectedText(EvalCase evalCase) {
        return evalCase.getExpected() == null ? "" : evalCase.getExpected();
    }

    private void writeReport(EvalReport report) {
        try {
            Path parent = reportPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(reportPath, report.toMarkdown(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            // 报告写不出去不影响评测结论，只在日志里留痕
            log.warn("评测报告写入失败: path={}, err={}", reportPath, e.getMessage());
        }
    }

    /** 报告路径（对外暴露，方便脚本断言文件已生成）。 */
    public String reportPath() {
        return reportPath.toString();
    }

    /** 用例总数，供健康检查/脚本快速核对 golden set 是否已灌入。 */
    public long caseCount() {
        return caseRepository.count();
    }

    /** 把类别名转成枚举，未知值返回 {@code null}。 */
    public static EvalCategory categoryOf(String raw) {
        return EvalCategory.of(raw == null ? null : raw.toUpperCase(Locale.ROOT));
    }
}
