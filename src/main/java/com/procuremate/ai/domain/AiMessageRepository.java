package com.procuremate.ai.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** AI 消息仓储。 */
public interface AiMessageRepository extends JpaRepository<AiMessage, Long> {

    /** 按会话正序取全部消息：模型补历史时按时间正序。 */
    List<AiMessage> findByConversationIdOrderByCreatedAtAscIdAsc(Long conversationId);

    void deleteByConversationId(Long conversationId);
}
