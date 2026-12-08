package com.procuremate.kb.embedding;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/**
 * 本地确定性向量（开发/测试用）。
 *
 * <p>不是"假装能懂语义"——它做的是**字符 n-gram 哈希 + 桶聚合**：把文本切成 1~3 字的
 * 滑动窗口，每个窗口用 SHA-256 取前 8 字节映射到 {@code [0, dimensions)} 的桶上累加，
 * 再做 L2 归一化。效果是"字面相近的文本余弦相似度高"，对中文短查询（"质量异议期多久"）
 * 这类字面重合度高的场景足够跑通检索链路与端到端脚本。
 *
 * <p>**不要在生产开启**：它没有跨词泛化能力，同义改写召回不了。生产用
 * {@code ai.embedding.provider=remote}。
 *
 * <p>确定性很重要：同一文本重复索引必须得到同一向量，否则重建索引后检索结果会抖动。
 */
public class LocalHashEmbedding implements EmbeddingPort {

    private static final Logger log = LoggerFactory.getLogger(LocalHashEmbedding.class);

    private final int dimensions;

    public LocalHashEmbedding(int dimensions) {
        if (dimensions <= 0) {
            throw new IllegalArgumentException("dimensions must be positive");
        }
        this.dimensions = dimensions;
        log.warn("知识库使用本地哈希向量（仅开发/测试可用，无跨词泛化能力）: dimensions={}", dimensions);
    }

    @Override
    public float[] embed(String text) {
        float[] vector = new float[dimensions];
        String normalized = text == null ? "" : text.toLowerCase(Locale.ROOT);
        // 中文按字切，英文/数字按字母数字切：统一先压成小写并去掉空白，避免"1 0 u f"这类切法。
        String compact = normalized.replaceAll("\\s+", "");
        if (compact.isEmpty()) {
            // 全零向量会让余弦相似度变 NaN，统一给一个固定方向的单位向量。
            vector[0] = 1.0f;
            return vector;
        }
        for (int n = 1; n <= 3; n++) {
            // 长 n-gram 权重更高：字面越长，区分度越强。
            float weight = n;
            for (int i = 0; i + n <= compact.length(); i++) {
                String gram = compact.substring(i, i + n);
                int bucket = Math.floorMod(hash(gram), dimensions);
                vector[bucket] += weight;
            }
        }
        return l2Normalize(vector);
    }

    @Override
    public int dimensions() {
        return dimensions;
    }

    @Override
    public String model() {
        return "local-hash-" + dimensions;
    }

    @Override
    public boolean available() {
        return true;
    }

    private static int hash(String gram) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(gram.getBytes(StandardCharsets.UTF_8));
            int value = 0;
            for (int i = 0; i < 4; i++) {
                value = (value << 8) | (bytes[i] & 0xFF);
            }
            return value;
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JLS 强制要求必须提供的算法，这里不可能发生。
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    static float[] l2Normalize(float[] vector) {
        double sum = 0;
        for (float v : vector) {
            sum += (double) v * v;
        }
        if (sum <= 0) {
            vector[0] = 1.0f;
            return vector;
        }
        double norm = Math.sqrt(sum);
        for (int i = 0; i < vector.length; i++) {
            vector[i] = (float) (vector[i] / norm);
        }
        return vector;
    }
}
