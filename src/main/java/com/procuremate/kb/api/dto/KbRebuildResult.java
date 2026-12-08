package com.procuremate.kb.api.dto;

/**
 * 全量重建结果（docs/03 3.10 {@code POST /kb/rebuild}）。
 *
 * <p>重建是异步的：接口先返回排队的文档数，前端再通过各文档的
 * {@code index-status} 轮询进度。{@code documents} 为 0 表示当前没有 READY 文档需要重建。
 */
public record KbRebuildResult(
        boolean accepted,
        int documents,
        int chunksBefore,
        String message) {
}
