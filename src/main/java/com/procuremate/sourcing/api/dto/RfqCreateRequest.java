package com.procuremate.sourcing.api.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 创建询价单（docs/03 3.6）。
 *
 * @param deadline ISO-8601 截止时间，带不带时区都接受（{@code 2026-12-12T18:00:00+08:00}
 *                 或 {@code 2026-12-12T18:00:00}），落库时统一转成东八区本地时间
 */
public record RfqCreateRequest(
        @NotNull(message = "prId 不能为空") Long prId,
        @NotEmpty(message = "受邀供应商不能为空")
        @Size(max = 20, message = "一次最多邀请 20 家供应商") List<String> supplierCodes,
        String deadline) {
}
