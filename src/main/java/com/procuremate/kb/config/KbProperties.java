package com.procuremate.kb.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 知识库与 RAG 配置（docs/06 6.4）。
 *
 * <p>阈值默认 0.65 是**针对真实 embedding 模型**的经验值（docs/04 4.6）。
 * 开发环境若把 {@code ai.embedding.provider} 切成 {@code local-hash}，
 * 余弦分数分布会整体偏低，需要在 {@code application.yml} 里显式调低
 * {@code ai.rag.similarity-threshold}，否则召回恒为空。这个差异已记入
 * {@code docs/DECISIONS.md}。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ai.rag")
public class KbProperties {

    /** 单路召回数量（docs/06 6.4：5–50）。 */
    private int topK = 20;

    /** 最终拼进上下文的片段数（docs/06 6.4：3–10）。 */
    private int finalTopN = 6;

    /** 相似度下限，低于该值丢弃（docs/06 6.4：0.4–0.9）。 */
    private double similarityThreshold = 0.65;

    /** RRF 融合常数 k（docs/06 6.4：60；值越大各名次分差越平缓）。 */
    private int rrfK = 60;

    /** 单文件大小上限，默认 10MB，与 {@code spring.servlet.multipart.max-file-size} 一致。 */
    private long maxFileBytes = 10L * 1024 * 1024;

    /** 索引线程池并发：索引是 IO 密集（下载文件 + 调向量接口），不需要很多线程。 */
    private int indexConcurrency = 2;
}
