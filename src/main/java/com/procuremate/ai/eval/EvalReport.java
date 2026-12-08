package com.procuremate.ai.eval;

import java.util.List;

/**
 * 一次评测的结果（T6.1 DoD：能出报告）。
 *
 * @param generatedAt 报告生成时间，便于对比多次重放
 * @param tookMs      总耗时
 * @param items       逐条明细，顺序与 golden set 一致
 */
public record EvalReport(
        String generatedAt,
        long tookMs,
        int total,
        int passed,
        int failed,
        int skipped,
        List<Item> items) {

    /** 单条用例的结果。 */
    public record Item(
            String caseNo,
            String category,
            String question,
            String expected,
            String actual,
            Status status,
            String detail) {
    }

    /** PASS 通过 / FAIL 不通过 / SKIP 跳过（多为需要真实模型但未配置 Key）。 */
    public enum Status {
        PASS, FAIL, SKIP
    }

    /** 通过率，保留 4 位小数；分母不含跳过项（跳过的没被评过，算进去会虚高）。 */
    public double passRate() {
        int evaluated = passed + failed;
        if (evaluated == 0) {
            return 0.0;
        }
        return Math.round(passed * 10000.0 / evaluated) / 10000.0;
    }

    /** 渲染成 Markdown，直接写 {@code target/ai-eval-report.md}。 */
    public String toMarkdown() {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("# AI 评测报告\n\n");
        sb.append("- 生成时间：").append(generatedAt).append('\n');
        sb.append("- 总耗时：").append(tookMs).append(" ms\n");
        sb.append("- 用例总数：").append(total)
                .append("（通过 ").append(passed)
                .append(" / 失败 ").append(failed)
                .append(" / 跳过 ").append(skipped).append("）\n");
        sb.append("- 通过率：").append(String.format("%.2f%%", passRate() * 100))
                .append("（分母不含跳过项）\n\n");
        sb.append("| 用例 | 类别 | 状态 | 期望 | 实际 | 说明 |\n");
        sb.append("|---|---|---|---|---|---|\n");
        for (Item item : items) {
            sb.append("| ").append(nvl(item.caseNo()))
                    .append(" | ").append(nvl(item.category()))
                    .append(" | ").append(mark(item.status()))
                    .append(" | ").append(escape(nvl(item.expected())))
                    .append(" | ").append(escape(nvl(item.actual())))
                    .append(" | ").append(escape(nvl(item.detail())))
                    .append(" |\n");
        }
        return sb.toString();
    }

    private static String mark(Status status) {
        if (status == null) {
            return "-";
        }
        return switch (status) {
            case PASS -> "✅ 通过";
            case FAIL -> "❌ 失败";
            case SKIP -> "⏭ 跳过";
        };
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }

    /** 表格里的竖线与换行会把 Markdown 表格撑坏。 */
    private static String escape(String value) {
        return value.replace("|", "\\|").replace("\r", " ").replace("\n", " ");
    }
}
