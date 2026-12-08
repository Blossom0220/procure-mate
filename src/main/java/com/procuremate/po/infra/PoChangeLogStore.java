package com.procuremate.po.infra;

import com.procuremate.common.security.CurrentUser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 订单变更日志（{@code po_change_log}）。
 *
 * <p>只有"不阻断但需要留痕"的场景才写这里——当前是 PR 预估金额与实际下单金额差异超 20%
 * （docs/07 边界 18：不阻断，仅记录）。表结构在 V1 里很简单，直接用 JdbcTemplate 写，
 * 不为它单独建实体。
 */
@Repository
public class PoChangeLogStore {

    private final JdbcTemplate jdbcTemplate;

    public PoChangeLogStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void record(Long poId, String field, String oldValue, String newValue, String reason) {
        String user;
        try {
            user = CurrentUser.username();
        } catch (RuntimeException e) {
            user = null;
        }
        jdbcTemplate.update("""
                        insert into po_change_log (po_id, field, old_value, new_value, reason, created_by)
                        values (?, ?, ?, ?, ?, ?)
                        """,
                poId, field, oldValue, newValue, reason, user == null || user.isBlank() ? "system" : user);
    }
}
