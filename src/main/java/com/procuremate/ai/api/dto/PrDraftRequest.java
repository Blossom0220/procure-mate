package com.procuremate.ai.api.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 自然语言建申请请求（docs/03 3.11 {@code POST /ai/pr/draft}）。
 *
 * <p>长度不在这里限：{@code docs/04 4.8} 规定超长要走业务码 {@code 90008}（HTTP 200），
 * 而不是参数校验的 {@code 10001}（HTTP 400）。之前这里挂了 {@code @Size(max=500)}，
 * 结果 2001 字的输入被 Bean Validation 先拦成 10001，与契约不符。
 * 上限统一由 {@code AiGate} 按 {@code ai.limits.max-input-chars} 判定。
 */
public record PrDraftRequest(
        @NotBlank(message = "文本不能为空")
        String text) {
}
