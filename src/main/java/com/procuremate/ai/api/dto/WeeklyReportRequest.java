package com.procuremate.ai.api.dto;

import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;

/**
 * 周报请求（docs/03 3.11 {@code POST /ai/report/weekly}，T5.4）。
 *
 * @param from 统计起始日（含当天 00:00）
 * @param to   统计结束日（含当天 23:59:59）
 */
public record WeeklyReportRequest(@NotNull(message = "from 不能为空") LocalDate from,
                                  @NotNull(message = "to 不能为空") LocalDate to) {
}
