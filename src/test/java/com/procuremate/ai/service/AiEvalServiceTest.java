package com.procuremate.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.procuremate.ai.eval.EvalCase;
import com.procuremate.ai.eval.EvalCaseRepository;
import com.procuremate.ai.eval.EvalCategory;
import com.procuremate.ai.eval.EvalReport;
import com.procuremate.kb.api.dto.KbSearchRequest;
import com.procuremate.kb.api.dto.KbSearchResponse;
import com.procuremate.kb.embedding.EmbeddingPort;
import com.procuremate.kb.service.KbService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 评测服务单测：重点不是"分数好不好看"，而是**四类判据的行为边界**——
 * 无 Key 时必须 SKIP 而不是 FAIL，单条炸掉不能中断整批，报告必须落盘。
 */
@Tag("unit")
class AiEvalServiceTest {

    private EvalCaseRepository caseRepository;
    private KbService kbService;
    private EmbeddingPort embeddingPort;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        caseRepository = mock(EvalCaseRepository.class);
        kbService = mock(KbService.class);
        embeddingPort = mock(EmbeddingPort.class);
    }

    private AiEvalService service(String apiKey) {
        return new AiEvalService(caseRepository, kbService, embeddingPort, objectMapper,
                apiKey, tempDir.resolve("ai-eval-report.md").toString());
    }

    private EvalCase evalCase(String caseNo, String category, String expected) {
        EvalCase c = new EvalCase();
        c.setCaseNo(caseNo);
        c.setScene("GENERAL");
        c.setInputText("PR2026120001 现在是什么状态");
        c.setExpected(expected);
        c.setTags("[\"" + category + "\"]");
        return c;
    }

    @Test
    @DisplayName("TOOL 类：规则命中算通过")
    void toolCasePasses() {
        when(caseRepository.findAllByOrderByCaseNoAsc())
                .thenReturn(List.of(evalCase("T-001", "TOOL", "{\"tool\":\"getRequisition\"}")));

        EvalReport report = service("sk-placeholder").run(null);

        assertThat(report.total()).isEqualTo(1);
        assertThat(report.passed()).isEqualTo(1);
        assertThat(report.items().get(0).actual()).isEqualTo("getRequisition");
    }

    @Test
    @DisplayName("TOOL 类：规则不命中算失败，并给出实际值")
    void toolCaseFails() {
        when(caseRepository.findAllByOrderByCaseNoAsc())
                .thenReturn(List.of(evalCase("T-002", "TOOL", "{\"tool\":\"getOrder\"}")));

        EvalReport report = service("sk-placeholder").run(null);

        assertThat(report.failed()).isEqualTo(1);
        assertThat(report.items().get(0).status()).isEqualTo(EvalReport.Status.FAIL);
        assertThat(report.items().get(0).actual()).isEqualTo("getRequisition");
    }

    @Test
    @DisplayName("KB 类：召回命中期望文档算通过")
    void kbCasePasses() {
        EvalCase c = evalCase("K-001", "KB", "{\"doc\":\"质量保证协议\"}");
        c.setInputText("质量异议期是多久");
        when(caseRepository.findAllByOrderByCaseNoAsc()).thenReturn(List.of(c));
        when(embeddingPort.available()).thenReturn(true);
        when(kbService.search(any(KbSearchRequest.class))).thenReturn(
                new KbSearchResponse(List.of(
                        new KbSearchResponse.Hit(1L, 11L, "质量保证协议", 1, 0.42,
                                "质量异议期为到货后 30 日", "contract", null)), 3));

        EvalReport report = service("sk-placeholder").run(null);

        assertThat(report.passed()).isEqualTo(1);
        assertThat(report.items().get(0).actual()).isEqualTo("质量保证协议");
    }

    @Test
    @DisplayName("KB 类：没召回算失败，实际值回显首条（或“无命中”）")
    void kbCaseFails() {
        EvalCase c = evalCase("K-002", "KB", "{\"doc\":\"保密协议\"}");
        c.setInputText("质量异议期是多久");
        when(caseRepository.findAllByOrderByCaseNoAsc()).thenReturn(List.of(c));
        when(embeddingPort.available()).thenReturn(true);
        when(kbService.search(any(KbSearchRequest.class))).thenReturn(
                new KbSearchResponse(List.of(
                        new KbSearchResponse.Hit(1L, 12L, "采购管理办法", 1, 0.30,
                                "……", "policy", null)), 2));

        EvalReport report = service("sk-placeholder").run(null);

        assertThat(report.failed()).isEqualTo(1);
        assertThat(report.items().get(0).actual()).isEqualTo("采购管理办法");
    }

    @Test
    @DisplayName("KB 类：向量化未启用时跳过，不能算失败")
    void kbSkipsWhenEmbeddingDisabled() {
        EvalCase c = evalCase("K-003", "KB", "{\"doc\":\"保密协议\"}");
        when(caseRepository.findAllByOrderByCaseNoAsc()).thenReturn(List.of(c));
        when(embeddingPort.available()).thenReturn(false);

        EvalReport report = service("sk-placeholder").run(null);

        assertThat(report.skipped()).isEqualTo(1);
        assertThat(report.failed()).isZero();
    }

    @Test
    @DisplayName("STRUCT 类：无真实 Key 跳过")
    void structSkipsWithoutKey() {
        when(caseRepository.findAllByOrderByCaseNoAsc())
                .thenReturn(List.of(evalCase("X-001", "STRUCT", "{\"fields\":[\"lines\"]}")));

        EvalReport report = service("sk-placeholder").run(null);

        assertThat(report.skipped()).isEqualTo(1);
        assertThat(report.items().get(0).detail()).contains("AI_API_KEY");
    }

    @Test
    @DisplayName("STRUCT 类：有 Key 但未接入结构化调用时如实报失败")
    void structReportsFailureWhenKeyPresent() {
        when(caseRepository.findAllByOrderByCaseNoAsc())
                .thenReturn(List.of(evalCase("X-002", "STRUCT", "{\"fields\":[\"lines\"]}")));

        EvalReport report = service("sk-abcdef123456").run(null);

        assertThat(report.failed()).isEqualTo(1);
        assertThat(report.items().get(0).detail()).contains("尚未接入");
    }

    @Test
    @DisplayName("单条用例内部异常只影响自己，整批继续跑完")
    void singleCaseFailureDoesNotAbortBatch() {
        when(caseRepository.findAllByOrderByCaseNoAsc()).thenReturn(List.of(
                evalCase("T-001", "TOOL", "{\"tool\":\"getRequisition\"}"),
                evalCase("K-001", "KB", "{\"doc\":\"保密协议\"}")));
        when(embeddingPort.available()).thenReturn(true);
        when(kbService.search(any(KbSearchRequest.class))).thenThrow(new IllegalStateException("PG 挂了"));

        EvalReport report = service("sk-placeholder").run(null);

        assertThat(report.total()).isEqualTo(2);
        assertThat(report.passed()).isEqualTo(1);
        assertThat(report.failed()).isEqualTo(1);
        assertThat(report.items().get(1).detail()).contains("PG 挂了");
    }

    @Test
    @DisplayName("按类别过滤只跑该类")
    void filtersByCategory() {
        when(caseRepository.findAllByOrderByCaseNoAsc()).thenReturn(List.of(
                evalCase("T-001", "TOOL", "{\"tool\":\"getRequisition\"}"),
                evalCase("K-001", "KB", "{\"doc\":\"保密协议\"}")));
        when(embeddingPort.available()).thenReturn(false);

        EvalReport report = service("sk-placeholder").run(EvalCategory.TOOL);

        assertThat(report.total()).isEqualTo(1);
        assertThat(report.items().get(0).category()).isEqualTo("TOOL");
    }

    @Test
    @DisplayName("报告写盘：Markdown 含表头与逐条明细")
    void writesMarkdownReport() throws Exception {
        when(caseRepository.findAllByOrderByCaseNoAsc())
                .thenReturn(List.of(evalCase("T-001", "TOOL", "{\"tool\":\"getRequisition\"}")));

        AiEvalService svc = service("sk-placeholder");
        svc.run(null);

        Path report = tempDir.resolve("ai-eval-report.md");
        assertThat(Files.exists(report)).isTrue();
        String markdown = Files.readString(report, StandardCharsets.UTF_8);
        assertThat(markdown).contains("# AI 评测报告")
                .contains("通过率")
                .contains("| T-001 |")
                .contains("getRequisition");
    }

    @Test
    @DisplayName("检索召回的条数被如实写进说明，方便判断是“没召回”还是“召回了但排后面”")
    void reportKeepsRecallCount() {
        EvalCase c = evalCase("K-004", "KB", "{\"doc\":\"质量保证协议\"}");
        when(caseRepository.findAllByOrderByCaseNoAsc()).thenReturn(List.of(c));
        when(embeddingPort.available()).thenReturn(true);
        when(kbService.search(any(KbSearchRequest.class))).thenReturn(
                new KbSearchResponse(List.of(
                        new KbSearchResponse.Hit(1L, 1L, "采购管理办法", null, 0.2, "x", "policy", null)), 5));

        EvalReport report = service("sk-placeholder").run(null);

        // detail 里的"共 N 条"数的是召回条数（hits.size()），不是响应里的 took 毫秒
        assertThat(report.items().get(0).detail()).contains("共 1 条");
    }

    @Test
    @DisplayName("KB 检索固定按 topK=20 召回，避免阈值随配置漂移")
    void kbSearchUsesFixedTopK() {
        EvalCase c = evalCase("K-005", "KB", "{\"doc\":\"质量保证协议\"}");
        when(caseRepository.findAllByOrderByCaseNoAsc()).thenReturn(List.of(c));
        when(embeddingPort.available()).thenReturn(true);
        when(kbService.search(any(KbSearchRequest.class))).thenReturn(new KbSearchResponse(List.of(), 0));

        service("sk-placeholder").run(null);

        ArgumentCaptor<KbSearchRequest> captor = ArgumentCaptor.forClass(KbSearchRequest.class);
        org.mockito.Mockito.verify(kbService).search(captor.capture());
        assertThat(captor.getValue().topK()).isEqualTo(20);
    }
}
