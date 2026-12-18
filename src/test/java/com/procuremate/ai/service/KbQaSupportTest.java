package com.procuremate.ai.service;

import com.procuremate.kb.api.dto.KbSearchResponse;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code KB_QA} 的上下文拼装/引用映射（B14 单测）。
 *
 * <p>编号必须严格按命中顺序——模型回答里的 {@code [n]} 靠它映射回
 * {@code chunkId/documentId/title/pageNo}，错一位引用就张冠李戴。
 */
@Tag("unit")
class KbQaSupportTest {

    private static KbSearchResponse.Hit hit(long chunkId, long docId, String title,
                                            Integer pageNo, String content) {
        return new KbSearchResponse.Hit(chunkId, docId, title, pageNo, 0.9, content, "contract", null);
    }

    @Test
    void noEvidenceTextIsFixed() {
        assertThat(KbQaSupport.NO_EVIDENCE).isEqualTo("知识库中未找到相关依据。");
    }

    @Test
    void buildContextNumbersHitsAndCarriesTitleAndPage() {
        String context = KbQaSupport.buildContext(List.of(
                hit(11, 5, "质量异议期制度", 3, "验收后 7 日内提出"),
                hit(12, 6, null, null, "第二段正文")), 1200);

        assertThat(context).startsWith("<context>").endsWith("</context>");
        assertThat(context).contains("[1] 《质量异议期制度》 第3页");
        assertThat(context).contains("[1] 《质量异议期制度》 第3页\n验收后 7 日内提出");
        assertThat(context).contains("[2] \n第二段正文");
        assertThat(context).doesNotContain("《null》");
    }

    @Test
    void buildContextTruncatesLongHit() {
        String content = "甲".repeat(2000);

        String context = KbQaSupport.buildContext(List.of(hit(11, 5, "制度", 1, content)), 100);

        assertThat(context).contains("甲".repeat(100) + "…");
        assertThat(context).doesNotContain("甲".repeat(101));
    }

    @Test
    void systemWithContextAppendsContextAfterTemplate() {
        String system = KbQaSupport.systemWithContext("问答模板", 
                List.of(hit(11, 5, "制度", 1, "正文")), 1200);

        assertThat(system).startsWith("问答模板\n\n<context>");
    }

    @Test
    void citationsCarryIndexAndMetadata() {
        List<Map<String, Object>> citations = KbQaSupport.citations(List.of(
                hit(11, 5, "质量异议期制度", 3, "正文"),
                hit(12, 6, null, null, "正文二")));

        assertThat(citations).hasSize(2);
        Map<String, Object> first = citations.get(0);
        assertThat(first).containsEntry("index", 1)
                .containsEntry("title", "质量异议期制度")
                .containsEntry("pageNo", 3)
                .containsEntry("chunkId", 11L)
                .containsEntry("documentId", 5L);
        Map<String, Object> second = citations.get(1);
        assertThat(second).containsEntry("index", 2);
        assertThat(second.containsKey("pageNo")).isTrue();
        assertThat(second.get("pageNo")).isNull();
    }

    @Test
    void citationsOfEmptyHitsIsEmpty() {
        assertThat(KbQaSupport.citations(List.of())).isEmpty();
    }
}
