-- ============================================================================
-- V4：幂等表补充请求指纹
-- 依据 docs/07 第 7.6 节：同一 Idempotency-Key、请求体不同必须返回 10007。
-- pf_idempotency 原表只有 (user_id, request_path, idem_key, response_*)，
-- 无法判断 body 是否一致，故补 request_hash（SHA-256 hex）。
-- ============================================================================

alter table pf_idempotency
    add column request_hash varchar(64) not null default '' comment '请求体 SHA-256' after idem_key;
