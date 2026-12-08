package com.procuremate.ai.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** AI 会话仓储。 */
public interface AiConversationRepository extends JpaRepository<AiConversation, Long> {

    /** 归属校验用：只能按 id + userId 取，避免越权读别人的会话。 */
    Optional<AiConversation> findByIdAndUserId(Long id, Long userId);

    List<AiConversation> findByUserIdOrderByUpdatedAtDesc(Long userId);
}
