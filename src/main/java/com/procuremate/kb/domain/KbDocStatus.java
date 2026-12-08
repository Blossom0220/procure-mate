package com.procuremate.kb.domain;

/**
 * 知识库文档状态（{@code kb_document.status} 的 check 约束枚举）。
 *
 * <p>生命周期：上传即 {@link #INDEXING}，异步索引成功后 {@link #READY}，失败
 * {@link #FAILED}，软删 {@link #DELETED}。{@link #EXPIRED} 由有效期判定任务标注，
 * 检索时与 {@code DELETED} 一样不可见。
 */
public final class KbDocStatus {

    /** 索引中：已落元数据，切片与向量尚未就绪，检索不可见。 */
    public static final String INDEXING = "INDEXING";

    /** 就绪：全部分片已写入 {@code vec_chunk}，可被检索。 */
    public static final String READY = "READY";

    /** 索引失败：{@code errorMsg} 有值，可重新触发索引。 */
    public static final String FAILED = "FAILED";

    /** 已过期：{@code valid_to} 早于今天，检索不可见但保留可查。 */
    public static final String EXPIRED = "EXPIRED";

    /** 已删除：软删，检索立即不可见（docs/03 3.10）。 */
    public static final String DELETED = "DELETED";

    private KbDocStatus() {
    }

    /** 检索可见性：只有 READY 且未软删的文档参与召回。 */
    public static boolean searchable(String status) {
        return READY.equals(status);
    }
}
