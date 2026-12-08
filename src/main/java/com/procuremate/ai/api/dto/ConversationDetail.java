package com.procuremate.ai.api.dto;

/**
 * 会话详情（{@code GET /ai/conversations/{id}}）：头 + 消息流。
 *
 * <p>{@code messages} 只含 {@code user / assistant} 两类角色——{@code tool} 是模型内部
 * 中间产物，回放视图里出现只会让人困惑。
 */
public record ConversationDetail(ConversationView conversation, java.util.List<MessageView> messages) {
}
