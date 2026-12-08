package com.procuremate.kb.embedding;

import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;

/**
 * 关闭态向量化实现。
 *
 * <p>{@code ai.embedding.provider=disabled} 时装配它：应用照常启动、知识库元数据照常可管，
 * 只有"要算向量"的动作（索引、检索）返回 {@code 80002}。这是 docs/06 6.5
 * "无 Key 也能跑"的落点——不用把 KB 端点全部摘掉。
 */
public class DisabledEmbedding implements EmbeddingPort {

    private final int dimensions;

    public DisabledEmbedding(int dimensions) {
        this.dimensions = dimensions;
    }

    @Override
    public float[] embed(String text) {
        throw new BizException(ErrorCode.INDEX_FAILED, "向量化服务未启用，请配置 ai.embedding.provider", null);
    }

    @Override
    public int dimensions() {
        return dimensions;
    }

    @Override
    public String model() {
        return "disabled";
    }

    @Override
    public boolean available() {
        return false;
    }
}
