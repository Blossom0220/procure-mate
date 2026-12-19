package com.procuremate.ai.api.dto;

/**
 * 周报响应（docs/03 3.11 {@code POST /ai/report/weekly}，T5.4）。
 *
 * @param markdown 可直接渲染的 Markdown 周报正文
 * @param stats    系统统计好的事实数字（模型不得修改）
 */
public record WeeklyReportView(String markdown, Stats stats) {

    /**
     * 周报统计口径（均为系统直查数据库，模型只引用）：
     * <ul>
     *   <li>{@code prCount}：区间内新建的采购申请数（全部状态）；</li>
     *   <li>{@code poAmount}：区间内新建且未草稿/取消的采购订单金额合计，2 位小数字符串；</li>
     *   <li>{@code anomalyCount}：区间内产生的三单匹配差异记录数。</li>
     * </ul>
     */
    public record Stats(long prCount, String poAmount, long anomalyCount) {
    }
}
