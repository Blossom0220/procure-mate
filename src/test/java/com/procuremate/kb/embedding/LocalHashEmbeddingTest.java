package com.procuremate.kb.embedding;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 本地哈希向量实现单测。
 *
 * <p>它存在的唯一理由是"没有 API Key 也能跑通检索链路"，所以测试也只关心
 * 三件事：维度正确、L2 归一化正确、同文同向量（确定性）。前两条错了会让
 * PostgreSQL 的 {@code ::vector} 写入失败，第三条错了会让端到端脚本的
 * 相似度断言变成随机数。
 */
@Tag("unit")
class LocalHashEmbeddingTest {

    @Test
    @DisplayName("维度与配置一致")
    void returnsConfiguredDimensions() {
        LocalHashEmbedding embedding = new LocalHashEmbedding(1024);

        assertThat(embedding.dimensions()).isEqualTo(1024);
        assertThat(embedding.embed("质量异议期为到货后 7 个工作日")).hasSize(1024);
    }

    @Test
    @DisplayName("向量已 L2 归一化：模长为 1")
    void vectorsAreUnitLength() {
        LocalHashEmbedding embedding = new LocalHashEmbedding(256);

        float[] vector = embedding.embed("采购管理办法 第三章 验收与付款");

        double norm = 0;
        for (float value : vector) {
            norm += (double) value * value;
        }
        assertThat(Math.sqrt(norm)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-4));
    }

    @Test
    @DisplayName("相同文本得到完全相同的向量（确定性）")
    void sameTextSameVector() {
        LocalHashEmbedding embedding = new LocalHashEmbedding(128);

        float[] first = embedding.embed("框架合同 违约金 千分之三");
        float[] second = embedding.embed("框架合同 违约金 千分之三");

        assertThat(first).containsExactly(second);
    }

    @Test
    @DisplayName("不同文本的相关性显著低于自身")
    void similarTextsScoreHigherThanUnrelated() {
        LocalHashEmbedding embedding = new LocalHashEmbedding(512);

        float[] base = embedding.embed("供应商交付延期 逾期违约金 千分之三");
        float[] related = embedding.embed("供应商交付延期 逾期违约金 千分之三 计算方式");
        float[] unrelated = embedding.embed("营业执照 统一社会信用代码 有效期");

        double relatedScore = cosine(base, related);
        double unrelatedScore = cosine(base, unrelated);

        assertThat(relatedScore).isGreaterThan(unrelatedScore);
    }

    @Test
    @DisplayName("始终可用，模型标识为 local-hash")
    void alwaysAvailable() {
        LocalHashEmbedding embedding = new LocalHashEmbedding(64);

        assertThat(embedding.available()).isTrue();
        assertThat(embedding.model()).isEqualTo("local-hash-64");
    }

    private static double cosine(float[] left, float[] right) {
        double dot = 0;
        for (int i = 0; i < left.length; i++) {
            dot += (double) left[i] * right[i];
        }
        return dot;
    }
}
