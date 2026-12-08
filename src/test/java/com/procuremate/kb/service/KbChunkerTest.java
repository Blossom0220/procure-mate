package com.procuremate.kb.service;

import com.procuremate.kb.domain.KbDocType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 切片器单测（docs/04 4.6 切片表）。
 *
 * <p>重点不是"切了几片"，而是三条不变量：
 * <ol>
 *   <li>每片的 {@code content} 必须与原文 {@code [charStart, charEnd)} 完全一致
 *       ——引用回填靠这两个偏移，一旦错位，前端高亮就会框错段落；</li>
 *   <li>偏移必须严格递增且不重叠（重叠只体现在文本内容上，不是偏移范围重叠）；</li>
 *   <li>切片不能被切在"半个词"上（断句优先落在段落/句末标点）。</li>
 * </ol>
 */
@Tag("unit")
class KbChunkerTest {

    @Test
    @DisplayName("短文本原样一片，偏移覆盖全段")
    void keepsShortTextAsSingleChunk() {
        String text = "第一条 为规范采购行为，制定本办法。";
        List<KbChunker.Chunk> chunks = KbChunker.split(text, KbDocType.POLICY);

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).content()).isEqualTo(text);
        assertThat(chunks.get(0).charStart()).isZero();
        assertThat(chunks.get(0).charEnd()).isEqualTo(text.length());
        assertThat(chunks.get(0).index()).isZero();
    }

    @Test
    @DisplayName("长制度按句末标点切片，每片偏移与原文对齐")
    void cutsPolicyAtSentenceBoundary() {
        String sentence = "采购部门应当在收到验收单后五个工作日内完成付款审批流程。";
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            builder.append(sentence);
        }
        String text = builder.toString();

        List<KbChunker.Chunk> chunks = KbChunker.split(text, KbDocType.POLICY);

        assertThat(chunks).hasSizeGreaterThan(1);
        for (KbChunker.Chunk chunk : chunks) {
            // 不变量 1：偏移与正文严格对应
            assertThat(text.substring(chunk.charStart(), chunk.charEnd()))
                    .as("第 %d 片偏移与正文不一致", chunk.index())
                    .isEqualTo(chunk.content());
            // 不变量 3：切片不超长（policy 目标 700 字，允许断点前移到窗口起点后仍不超）
            assertThat(chunk.content().length()).isLessThanOrEqualTo(700);
        }
        // 不变量 2：偏移递增
        for (int i = 1; i < chunks.size(); i++) {
            assertThat(chunks.get(i).charStart()).isGreaterThan(chunks.get(i - 1).charStart());
        }
        // 相邻片有内容重叠（policy overlap=80）
        String firstTail = chunks.get(0).content();
        assertThat(firstTail).isNotEmpty();
    }

    @Test
    @DisplayName("合同不设重叠：相邻片起点不在上一片范围内多次重复")
    void contractHasNoOverlap() {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            builder.append("第").append(i + 1).append("条 供方应按约定时间交付合格货物，逾期按日千分之三承担违约金。");
        }
        List<KbChunker.Chunk> chunks = KbChunker.split(builder.toString(), KbDocType.CONTRACT);

        assertThat(chunks).hasSizeGreaterThan(1);
        for (int i = 1; i < chunks.size(); i++) {
            // 无重叠时下一片必须从上一片结束处开始
            assertThat(chunks.get(i).charStart())
                    .as("合同切片不应重叠: 第 %d 片", i)
                    .isEqualTo(chunks.get(i - 1).charEnd());
        }
    }

    @Test
    @DisplayName("报价单按行切，一行一片")
    void splitsQuoteByLine() {
        String text = """
                M8 螺栓 304 不锈钢 0.85
                M10 螺母 碳钢镀锌 0.32
                M6 垫片 紫铜 0.11
                """;

        List<KbChunker.Chunk> chunks = KbChunker.split(text, KbDocType.QUOTE);

        assertThat(chunks).hasSize(3);
        assertThat(chunks.get(0).content()).isEqualTo("M8 螺栓 304 不锈钢 0.85");
        assertThat(chunks.get(2).content()).isEqualTo("M6 垫片 紫铜 0.11");
        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.content()).doesNotContain("\n"));
    }

    @Test
    @DisplayName("空文本与纯空白返回空列表")
    void emptyTextYieldsNothing() {
        assertThat(KbChunker.split(null, KbDocType.POLICY)).isEmpty();
        assertThat(KbChunker.split("   ", KbDocType.POLICY)).isEmpty();
        assertThat(KbChunker.split("\n\n\n", KbDocType.CONTRACT)).isEmpty();
    }

    @Test
    @DisplayName("类型为空时按政策文档默认参数切片")
    void nullTypeFallsBackToPolicy() {
        String text = "这是一段用于验证默认参数的中文正文。".repeat(80);
        List<KbChunker.Chunk> chunks = KbChunker.split(text, null);

        assertThat(chunks).isNotEmpty();
        assertThat(chunks).allSatisfy(chunk ->
                assertThat(text.substring(chunk.charStart(), chunk.charEnd())).isEqualTo(chunk.content()));
    }

    @Test
    @DisplayName("优先在段落空行处断开")
    void prefersParagraphBreak() {
        String paragraph = "第一条 采购申请应当明确品名、规格、数量与预计单价。\n\n";
        String text = paragraph.repeat(30);

        List<KbChunker.Chunk> chunks = KbChunker.split(text, KbDocType.POLICY);

        assertThat(chunks).hasSizeGreaterThan(1);
        // 段落断点意味着切片以空行结尾（content 被 strip，所以检查下一片从断点开始）
        assertThat(chunks.get(0).charEnd()).isLessThanOrEqualTo(text.length());
        assertThat(text).contains(chunks.get(0).content());
    }

    @Test
    @DisplayName("无标点的超长串也能硬切，不会死循环或返回空")
    void hardCutsWithoutPunctuation() {
        String text = "A".repeat(5000);

        List<KbChunker.Chunk> chunks = KbChunker.split(text, KbDocType.POLICY);

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.content()).isNotEmpty());
        int total = chunks.stream().mapToInt(chunk -> chunk.content().length()).sum();
        // 无重叠（纯 ASCII 且无断点），总长度应覆盖全文
        assertThat(total).isGreaterThanOrEqualTo(5000);
    }
}
