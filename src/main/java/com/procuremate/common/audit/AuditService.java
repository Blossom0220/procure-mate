package com.procuremate.common.audit;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 审计写入服务。业务代码优先用 {@link Audit} 注解，需要显式控制的场景可直接调用。
 */
@Service
public class AuditService {

    private static final String INSERT = """
            insert into pf_audit_log (trace_id, user_id, action, entity_type, entity_id, detail)
            values (?, ?, ?, ?, ?, ?)
            """;

    private final JdbcTemplate jdbcTemplate;

    public AuditService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void record(Long userId, String action, String entityType, String entityId, String detailJson) {
        String traceId = org.slf4j.MDC.get("traceId");
        jdbcTemplate.update(INSERT, traceId == null ? "unknown" : traceId, userId,
                action, entityType, entityId == null ? "" : entityId, detailJson);
    }
}
