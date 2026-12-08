package com.procuremate.kb.api.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 文档视图（docs/03 3.10 {@code GET /kb/documents}、{@code GET /kb/documents/{id}}）。
 *
 * <p>{@code chunkCount} 是 MySQL 侧的冗余统计，真实切片在 PG；
 * 两者不一致说明索引中途失败，{@code KbService#detail} 会把 PG 实际条数一并回显，
 * 方便运维一眼看出"该重建了"。
 */
public record KbDocumentView(
        Long id,
        String title,
        String docType,
        String supplierCode,
        String categoryCode,
        Integer docVersion,
        String status,
        LocalDate validFrom,
        LocalDate validTo,
        Long fileId,
        Integer chunkCount,
        String editingStatus,
        LocalDateTime createdAt,
        String createdBy,
        LocalDateTime updatedAt) {
}
