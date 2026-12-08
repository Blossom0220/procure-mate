package com.procuremate.ai.api.dto;

/**
 * 一轮对话的入参（docs/03 3.11 {@code POST /ai/chat}）。
 *
 * <p>{@code conversationId} 为空表示新会话，服务端会把 meta 事件里的新 id 返给前端；
 * 非空则先做归属校验（别人的会话一律 10003）。
 */
public record ChatRequest(Long conversationId, String message, String scene, String context) {
}
