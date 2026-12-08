package com.procuremate.ai.api.dto;

/**
 * 一条消息（{@code user / assistant}）。
 *
 * <p>{@code toolCalls} / {@code citations} 原样透传 JSON 字符串：结构由模型决定，
 * 解析失败也不该让历史列表整体 500。
 */
public record MessageView(Long id, String role, String content, String toolCalls, String citations, String createdAt) {
}
