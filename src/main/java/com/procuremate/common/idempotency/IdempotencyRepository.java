package com.procuremate.common.idempotency;

import java.util.Optional;

/**
 * 幂等记录存取。抽象出来便于用内存实现写单元测试（无需数据库）。
 */
public interface IdempotencyRepository {

    /**
     * 占位：写入一条 {@code response_status=0} 的"处理中"记录，用于并发互斥。
     * 若同一 {@code (userId, path, key)} 已存在且未过期，返回 false。
     * 超过 2 分钟的"处理中"残留视为崩溃遗留，先清理再占位。
     */
    boolean reserve(long userId, String path, String key, String requestHash);

    /**
     * 写回首次响应（把占位记录补全）。
     */
    void complete(long userId, String path, String key, int responseStatus, String responseBody);

    /**
     * 查询 24 小时内的记录（含"处理中"，status=0）。
     */
    Optional<Record> findFresh(long userId, String path, String key);

    void delete(long userId, String path, String key);

    /**
     * @param requestHash 请求体 SHA-256，用于判断"同 key 不同 body"
     * @param status      首次响应的 HTTP 状态，0 表示仍在处理
     * @param body        首次响应体（UTF-8 JSON）
     */
    record Record(String requestHash, int status, String body) {
    }
}
