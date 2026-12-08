package com.procuremate.kb.infra;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDateTime;

/**
 * 文件元数据（{@code pf_file}，V1 建表）读写。
 *
 * <p>为什么用 {@link JdbcTemplate} 而不是实体：这张表没有 {@code updated_at}、
 * 没有 {@code version}、写入一次就不再改，做成实体只会为了满足 JPA 的约定
 * 加一堆 {@code @Transient}，得不偿失。
 *
 * <p>{@code object_key} 有唯一键 {@code uk_file_key}：同一对象重复上传直接复用 id
 * （见 {@link #findByObjectKey}），MinIO 侧 {@code put} 是幂等的。
 */
@Component
public class PfFileStore {

    private final JdbcTemplate mysql;

    public PfFileStore(JdbcTemplate mysql) {
        this.mysql = mysql;
    }

    /** 文件元数据。 */
    public record FileMeta(long id, String objectKey, String fileName, String contentType,
                           long sizeBytes, String sha256) {
    }

    public java.util.Optional<Long> findByObjectKey(String objectKey) {
        var ids = mysql.queryForList("select id from pf_file where object_key = ?", Long.class, objectKey);
        return ids.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(ids.get(0));
    }

    /** 插入并返回自增 id。 */
    public long insert(String objectKey, String fileName, String contentType,
                       long sizeBytes, String sha256, Long uploadedBy) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        mysql.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "insert into pf_file (object_key, file_name, content_type, size_bytes, sha256, uploaded_by, created_at) "
                            + "values (?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, objectKey);
            ps.setString(2, fileName);
            ps.setString(3, contentType == null ? "application/octet-stream" : contentType);
            ps.setLong(4, sizeBytes);
            ps.setString(5, sha256);
            ps.setLong(6, uploadedBy == null ? 0L : uploadedBy);
            ps.setObject(7, LocalDateTime.now());
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("pf_file 插入未返回主键");
        }
        return key.longValue();
    }

    public FileMeta find(long id) {
        var rows = mysql.query(
                "select id, object_key, file_name, content_type, size_bytes, sha256 from pf_file where id = ?",
                (rs, rowNum) -> new FileMeta(rs.getLong("id"), rs.getString("object_key"),
                        rs.getString("file_name"), rs.getString("content_type"),
                        rs.getLong("size_bytes"), rs.getString("sha256")),
                id);
        return rows.isEmpty() ? null : rows.get(0);
    }
}
