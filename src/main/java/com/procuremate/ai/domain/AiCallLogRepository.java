package com.procuremate.ai.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;

/** AI 调用日志仓储。 */
public interface AiCallLogRepository extends JpaRepository<AiCallLog, Long> {

    /** 日限额：按本地自然日统计成功与失败总数（失败也占额度，防重试风暴）。 */
    @Query("select count(l) from AiCallLog l where l.createdAt >= :since")
    long countSince(@Param("since") LocalDateTime since);

    /** 熔断用：统计最近的失败次数。 */
    @Query("select count(l) from AiCallLog l where l.createdAt >= :since and l.isSuccess = false")
    long countFailuresSince(@Param("since") LocalDateTime since);
}
