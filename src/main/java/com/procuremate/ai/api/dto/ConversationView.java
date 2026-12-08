package com.procuremate.ai.api.dto;

/**
 * 会话列表项（{@code GET /ai/conversations}）。
 *
 * <p>标题可能为空：首轮消息失败时不写 assistant 消息，{@code title} 就留空，
 * 前端显示"新会话"。
 */
public record ConversationView(Long id, String scene, String title, String updatedAt) {
}
