package com.procuremate.kb.service;

import com.procuremate.kb.domain.KbDocType;

import java.util.ArrayList;
import java.util.List;

/**
 * 文本切片器（docs/04 4.6「索引（离线）」表）。
 *
 * <p>为什么不用 Spring AI 的 {@code TokenTextSplitter}：本项目<b>不引入</b>向量存储
 * starter，也就没有引入 {@code spring-ai-commons} 的分片工具链；而且中文场景下
 * "按 token 切"与"按标点切"的实际效果差别不大，自己写反而能把
 * {@code char_start/char_end} 这两个字段精确落到原文偏移上——引用回填要靠它们。
 *
 * <p>token 与字符的换算：中文 1 个汉字约等于 1 个 token，英文约 4 字符 1 token。
 * 这里统一按"字符数 ≈ token 数"保守估算，宁可切片略小，也不要超出模型上下文。
 *
 * <p>断句优先级（从高到低）：段落空行 → 句末标点（。！？；）→ 逗号顿号 → 硬切。
 * 先在窗口尾部找断点，找不到就把断点前移到窗口起点，保证切片不超长。
 */
public final class KbChunker {

    /** 单个切片：正文 + 在原文中的字符区间（半开区间 [start, end)）。 */
    public record Chunk(int index, String content, int charStart, int charEnd) {
    }

    /** 一种文档类型的切片参数。 */
    private record Params(int targetChars, int overlapChars) {
    }

    private KbChunker() {
    }

    /**
     * 按文档类型选择参数后切片。
     *
     * @param text 已由 Tika 抽取出的纯文本
     * @param type 文档类型；null 按 {@code policy} 处理
     * @return 至少一个切片；空文本返回空列表
     */
    public static List<Chunk> split(String text, KbDocType type) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        KbDocType effective = type == null ? KbDocType.POLICY : type;
        // 报价单按行切：一行一个切片，不做窗口合并，否则不同物料的报价会混在一起。
        if (effective == KbDocType.QUOTE) {
            return splitByLine(text);
        }
        Params params = paramsOf(effective);
        return splitByWindow(text, params.targetChars(), params.overlapChars());
    }

    private static Params paramsOf(KbDocType type) {
        return switch (type) {
            // 制度：长文，按章条，允许 80 字重叠保证跨条语义连贯
            case POLICY -> new Params(700, 80);
            // 合同：按条款，条款之间语义独立，不重叠
            case CONTRACT -> new Params(500, 0);
            // 资质：整份/整页，短
            case CERT -> new Params(300, 0);
            // 案例：按单据，少量重叠
            case CASE -> new Params(500, 50);
            // QUOTE 走 splitByLine，这里给个兜底
            case QUOTE -> new Params(200, 0);
        };
    }

    private static List<Chunk> splitByLine(String text) {
        List<Chunk> chunks = new ArrayList<>();
        int cursor = 0;
        int index = 0;
        while (cursor < text.length()) {
            int lineEnd = text.indexOf('\n', cursor);
            if (lineEnd < 0) {
                lineEnd = text.length();
            }
            String line = text.substring(cursor, lineEnd).strip();
            if (!line.isEmpty()) {
                int start = cursor + (text.substring(cursor, lineEnd).length() - text.substring(cursor, lineEnd).stripLeading().length());
                chunks.add(new Chunk(index++, line, start, start + line.length()));
            }
            cursor = lineEnd + 1;
        }
        return chunks;
    }

    private static List<Chunk> splitByWindow(String text, int target, int overlap) {
        List<Chunk> chunks = new ArrayList<>();
        int length = text.length();
        int cursor = 0;
        int index = 0;
        // 最少前进的字符数：避免 overlap 过大导致死循环（每轮必须前进至少 1/4 窗口）
        int minAdvance = Math.max(1, target / 4);

        while (cursor < length) {
            int windowEnd = Math.min(cursor + target, length);
            int cut = windowEnd;
            if (windowEnd < length) {
                // 只在窗口长度的 60% 之后找断点，避免切出太碎的片段
                int searchFrom = cursor + (int) (target * 0.6);
                cut = findBreak(text, searchFrom, windowEnd);
            }
            if (cut <= cursor) {
                cut = Math.min(cursor + minAdvance, length);
            }
            String piece = text.substring(cursor, cut);
            String trimmed = piece.strip();
            if (!trimmed.isEmpty()) {
                int lead = piece.length() - piece.stripLeading().length();
                int start = cursor + lead;
                chunks.add(new Chunk(index++, trimmed, start, start + trimmed.length()));
            }
            if (cut >= length) {
                break;
            }
            int next = cut - overlap;
            // 保证前进，防止 overlap >= 本段长度时原地打转
            cursor = Math.max(next, cursor + minAdvance);
        }
        return chunks;
    }

    /**
     * 在 {@code [from, to)} 里从后往前找最合适的断点位置（返回断点之后的索引）。
     * 找不到返回 {@code to}（硬切）。
     */
    private static int findBreak(String text, int from, int to) {
        // 段落优先级最高：切在空行之后
        int paragraph = text.lastIndexOf("\n\n", to - 1);
        if (paragraph >= from) {
            return paragraph + 2;
        }
        // 句末标点
        for (int i = to - 1; i >= from; i--) {
            char c = text.charAt(i);
            if (c == '。' || c == '！' || c == '？' || c == '；' || c == '\n') {
                return i + 1;
            }
        }
        // 逗号顿号：最后手段，切在这里至少不会截断一个词
        for (int i = to - 1; i >= from; i--) {
            char c = text.charAt(i);
            if (c == '，' || c == '、' || c == ',' || c == ' ') {
                return i + 1;
            }
        }
        return to;
    }
}
