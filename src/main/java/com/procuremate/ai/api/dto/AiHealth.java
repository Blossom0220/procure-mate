package com.procuremate.ai.api.dto;

/**
 * 本机 {@code GET /ai/health}：让运维和端到端脚本一眼看清 AI 是"真关了"还是"配置漂了"。
 *
 * <p>刻意把 {@code enabled}（总开关）、{@code modelConfigured}（配了真 Key）、
 * {@code model}（当前模型名）分开报，排障时不需要翻 yml。
 */
public record AiHealth(
        boolean enabled,
        boolean modelConfigured,
        String model,
        String pricing,
        int maxInputChars,
        int maxToolCalls,
        int maxConcurrentPerUser,
        int dailyCalls,
        long timeoutMs) {
}
