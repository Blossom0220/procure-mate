package com.procuremate.common.sequence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.YearMonth;
import java.time.format.DateTimeFormatter;

/**
 * 业务单号生成：{@code PR2026120001} / {@code PO2026120001} 等。
 *
 * <p>序列存在 {@code pf_biz_seq(biz_type, period, cur_val)}，用
 * {@code insert ... on duplicate key update cur_val = cur_val + 1} 一条语句完成
 * "初始化或自增"，避免先 select 再 insert 的竞态（docs/DECISIONS 2026-12-07）。
 *
 * <p>取号必须在事务内调用：InnoDB 行锁保证并发下不重号；即使外层事务回滚，
 * 号段不回退——单号允许有空洞，但不允许重复。
 */
@Component
public class BizSeqGenerator {

    private static final DateTimeFormatter PERIOD = DateTimeFormatter.ofPattern("yyyyMM");

    private final JdbcTemplate jdbcTemplate;

    public BizSeqGenerator(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * @param bizType PR / RFQ / PO / GR / INV
     */
    public String next(String bizType) {
        String period = YearMonth.now().format(PERIOD);
        jdbcTemplate.update("""
                insert into pf_biz_seq (biz_type, period, cur_val)
                values (?, ?, 1)
                on duplicate key update cur_val = cur_val + 1
                """, bizType, period);
        Integer cur = jdbcTemplate.queryForObject(
                "select cur_val from pf_biz_seq where biz_type = ? and period = ?",
                Integer.class, bizType, period);
        return bizType + period + String.format("%04d", cur == null ? 1 : cur);
    }
}
