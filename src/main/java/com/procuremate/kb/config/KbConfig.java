package com.procuremate.kb.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 知识库配置装配。
 *
 * <p>注意这里<b>不配 {@code VectorStore}</b>：项目明确不引入
 * {@code spring-ai-starter-vector-store-pgvector}（docs/06 6.4 注），
 * 向量读写由 {@code kb.infra.ChunkStore} 用 {@code pgJdbcTemplate} 自己实现。
 */
@Configuration
@EnableConfigurationProperties(KbProperties.class)
public class KbConfig {

    private static final Logger log = LoggerFactory.getLogger(KbConfig.class);

    public KbConfig(KbProperties properties) {
        log.info("知识库参数: topK={}, finalTopN={}, similarityThreshold={}, rrfK={}, maxFileBytes={}",
                properties.getTopK(), properties.getFinalTopN(),
                properties.getSimilarityThreshold(), properties.getRrfK(),
                properties.getMaxFileBytes());
    }
}
