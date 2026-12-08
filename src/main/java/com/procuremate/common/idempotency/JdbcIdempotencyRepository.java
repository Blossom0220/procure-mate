package com.procuremate.common.idempotency;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * {@link IdempotencyRepository} 的 MySQL 实现，对应表 {@code pf_idempotency}。
 */
@Repository
public class JdbcIdempotencyRepository implements IdempotencyRepository {

    private static final String SELECT = """
            select request_hash, response_status, response_body
            from pf_idempotency
            where user_id = ? and request_path = ? and idem_key = ?
              and created_at >= date_sub(now(3), interval 24 hour)
            """;

    private static final String INSERT = """
            insert into pf_idempotency
                (user_id, request_path, idem_key, request_hash, response_status, response_body)
            values (?, ?, ?, ?, 0, '')
            """;

    private static final String COMPLETE = """
            update pf_idempotency
               set response_status = ?, response_body = ?
             where user_id = ? and request_path = ? and idem_key = ?
            """;

    private static final String DELETE = """
            delete from pf_idempotency where user_id = ? and request_path = ? and idem_key = ?
            """;

    private static final String DELETE_STALE = """
            delete from pf_idempotency
             where user_id = ? and request_path = ? and idem_key = ?
               and response_status = 0
               and created_at < date_sub(now(3), interval 2 minute)
            """;

    private final JdbcTemplate jdbcTemplate;

    public JdbcIdempotencyRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public boolean reserve(long userId, String path, String key, String requestHash) {
        jdbcTemplate.update(DELETE_STALE, userId, path, key);
        try {
            jdbcTemplate.update(INSERT, userId, path, key, requestHash);
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    @Override
    public void complete(long userId, String path, String key, int responseStatus, String responseBody) {
        jdbcTemplate.update(COMPLETE, responseStatus, responseBody, userId, path, key);
    }

    @Override
    public Optional<Record> findFresh(long userId, String path, String key) {
        List<Record> rows = jdbcTemplate.query(SELECT,
                (rs, i) -> new Record(rs.getString("request_hash"),
                        rs.getInt("response_status"), rs.getString("response_body")),
                userId, path, key);
        return rows.stream().findFirst();
    }

    @Override
    public void delete(long userId, String path, String key) {
        jdbcTemplate.update(DELETE, userId, path, key);
    }
}
