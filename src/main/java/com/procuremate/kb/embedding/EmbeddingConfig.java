package com.procuremate.kb.embedding;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 向量化实现装配（B10）。
 *
 * <p>用 {@code ai.embedding.provider} 三选一，而不是靠 {@code @ConditionalOnProperty}
 * 铺三个配置类：实现只有一个 Bean，选择逻辑集中在一处，排查"为什么检索报 80002"
 * 时只看这个文件即可。
 *
 * <ul>
 *   <li>{@code remote}：走 OpenAI 兼容 {@code /v1/embeddings}，Key 不可用时**降级为 disabled**
 *       而不是启动失败（docs/06 6.5）；</li>
 *   <li>{@code local-hash}：本地确定性哈希向量，供开发与端到端脚本使用；</li>
 *   <li>{@code disabled}（默认）：知识库元数据可管，索引与检索返回 80002。</li>
 * </ul>
 *
 * <p>默认值选 {@code disabled} 是刻意的：仓库里 {@code AI_API_KEY} 常是占位符，
 * 若默认 {@code remote}，每次启动都会在第一次检索时才炸，违反"启动即可用"。
 */
@Configuration
public class EmbeddingConfig {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingConfig.class);

    /** 占位符判定与 {@code AiController#health} 保持一致口径。 */
    private static boolean usable(String key) {
        return key != null && !key.isBlank() && !key.contains("placeholder");
    }

    @Bean
    public EmbeddingPort embeddingPort(
            @Value("${ai.embedding.provider:disabled}") String provider,
            @Value("${ai.embedding.base-url:${spring.ai.openai.base-url:}}") String baseUrl,
            @Value("${ai.embedding.api-key:${spring.ai.openai.api-key:}}") String apiKey,
            @Value("${ai.embedding.model:${spring.ai.openai.embedding.options.model:bge-m3}}") String model,
            @Value("${pgvector.dimensions:1024}") int dimensions) {

        String mode = provider == null ? "disabled" : provider.strip().toLowerCase();
        switch (mode) {
            case "remote" -> {
                if (!usable(apiKey)) {
                    log.warn("ai.embedding.provider=remote 但缺少可用 Key，降级为 disabled（检索将返回 80002）");
                    return new DisabledEmbedding(dimensions);
                }
                return new RemoteEmbedding(baseUrl, apiKey, model, dimensions);
            }
            case "local-hash" -> {
                return new LocalHashEmbedding(dimensions);
            }
            case "disabled" -> {
                log.info("知识库向量化未启用（ai.embedding.provider=disabled）");
                return new DisabledEmbedding(dimensions);
            }
            default -> {
                log.warn("未知的 ai.embedding.provider={}，按 disabled 处理", provider);
                return new DisabledEmbedding(dimensions);
            }
        }
    }
}
