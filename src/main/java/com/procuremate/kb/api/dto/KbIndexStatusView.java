package com.procuremate.kb.api.dto;

/**
 * 索引进度（docs/03 3.10 {@code GET /kb/documents/{id}/index-status}）。
 *
 * <p>{@code status} 取 {@code PENDING/RUNNING/SUCCESS/FAILED}（来自任务表），
 * 与文档自身的 {@code INDEXING/READY/FAILED} 是两个维度：文档状态回答"能不能检索"，
 * 任务状态回答"这一轮跑到哪了"。
 */
public record KbIndexStatusView(
        String status,
        String stage,
        Integer progress,
        String errorMsg) {
}
