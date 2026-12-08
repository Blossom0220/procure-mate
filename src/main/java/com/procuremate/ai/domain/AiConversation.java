package com.procuremate.ai.domain;

import com.procuremate.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * AI 会话（{@code as_conversation}，V1 建表）。
 *
 * <p>只存"会话头"，消息在 {@link AiMessage}。归属靠 {@code userId}：会话串号必须先校验
 * 归属（docs/05 5.5 ③），否则任何人拿到 id 就能读别人的对话。
 */
@Getter
@Setter
@Entity
@Table(name = "as_conversation")
public class AiConversation extends BaseEntity {

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "scene", nullable = false, length = 32)
    private String scene;

    @Column(name = "title", length = 200)
    private String title;
}
