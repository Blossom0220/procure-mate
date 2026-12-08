package com.procuremate.ai.domain;

import com.procuremate.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * AI 消息（{@code as_message}，V1 建表）。
 *
 * <p>{@code role} 取 {@code user / assistant / tool}；{@code toolCalls} 与
 * {@code citations} 存 JSON 字符串，查询时由调用方决定是否解析——用 String 而不是
 * 映射，是为了不让"某条消息结构变了"拖垮整表读写。
 */
@Getter
@Setter
@Entity
@Table(name = "as_message")
public class AiMessage extends BaseEntity {

    @Column(name = "conversation_id", nullable = false)
    private Long conversationId;

    /** user / assistant / tool。 */
    @Column(name = "role", nullable = false, length = 16)
    private String role;

    @Column(name = "content", columnDefinition = "text")
    private String content;

    @Column(name = "tool_calls", columnDefinition = "json")
    private String toolCalls;

    @Column(name = "citations", columnDefinition = "json")
    private String citations;

    @Column(name = "token_in", nullable = false)
    private Integer tokenIn = 0;

    @Column(name = "token_out", nullable = false)
    private Integer tokenOut = 0;
}
