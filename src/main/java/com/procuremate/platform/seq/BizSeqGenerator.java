package com.procuremate.platform.seq;

import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 单号生成器：{@code <前缀><yyyyMM><4位流水>}，如 PR2026120001。
 *
 * <p>实现要点：用 {@code insert ... on duplicate key update cur_val = cur_val + 1}
 * 在一条语句内完成"初始化或自增"，InnoDB 会对该行加排他锁，天然并发安全，
 * 无需 {@code select ... for update} 的两段式。
 *
 * <p>S7 引入 Redis 后改为 Redis INCR，此实现保留为降级路径。
 */
@Component
public class BizSeqGenerator {

    private static final DateTimeFormatter PERIOD = DateTimeFormatter.ofPattern("yyyyMM");
    private static final String UPSERT = """
            insert into pf_biz_seq (biz_type, period, cur_val) values (?, ?, 1)
            on duplicate key update cur_val = cur_val + 1
            """;
    private static final String CURRENT = "select cur_val from pf_biz_seq where biz_type = ? and period = ?";

    private final JdbcTemplate jdbcTemplate;

    public BizSeqGenerator(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * @param bizType 前缀，取值 PR / RFQ / PO / GR / INV
     */
    @Transactional
    public String next(String bizType) {
        String period = LocalDate.now().format(PERIOD);
        jdbcTemplate.update(UPSERT, bizType, period);
        List<Integer> rows = jdbcTemplate.queryForList(CURRENT, Integer.class, bizType, period);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "单号序列生成失败: " + bizType);
        }
        return bizType + period + String.format("%04d", rows.get(0));
    }
}
