package com.procuremate.kb.embedding;

import java.util.ArrayList;
import java.util.List;

/**
 * 向量化端口（B10）。
 *
 * <p>为什么抽一层接口而不是直接用 Spring AI 的 {@code EmbeddingModel}：
 * <ol>
 *   <li>本项目**不引入** {@code spring-ai-starter-vector-store-pgvector}（docs/06 6.4 注），
 *       向量存储是自己用 {@code JdbcTemplate} 写的，因此只需要"文本 → float[]"这一件事；</li>
 *   <li>开发机常常没有 API Key，需要一个**确定性、本地可跑**的实现让检索链路能被单测与
 *       端到端脚本覆盖；</li>
 *   <li>模型不可用时必须降级而不是启动失败（docs/06 6.5 硬性要求）。</li>
 * </ol>
 *
 * <p>约定：{@link #dimensions()} 必须与 {@code pgvector.dimensions}（默认 1024）一致，
 * 否则写 PG 时会报 {@code expected 1024 dimensions}。更换模型意味着重建 {@code vec_chunk}。
 */
public interface EmbeddingPort {

    /**
     * 单条文本向量化。
     *
     * @return 长度为 {@link #dimensions()} 的向量，已做 L2 归一化（便于余弦相似度直接点积）
     * @throws com.procuremate.common.error.BizException 未配置或调用失败时抛 {@code 80002}
     */
    float[] embed(String text);

    /**
     * 批量向量化。默认实现逐条调用，远端实现应覆盖为一次请求。
     */
    default List<float[]> embedAll(List<String> texts) {
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (String text : texts) {
            vectors.add(embed(text));
        }
        return vectors;
    }

    /** 向量维度，必须与 PG 侧 {@code vector(n)} 一致。 */
    int dimensions();

    /** 模型标识，写入日志与 {@code /ai/health}。 */
    String model();

    /** 当前是否可用；false 时检索应直接返回 80002 而不是发一次必然失败的请求。 */
    boolean available();
}
