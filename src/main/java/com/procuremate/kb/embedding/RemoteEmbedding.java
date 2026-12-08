package com.procuremate.kb.embedding;

import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI 兼容协议的远端向量化实现（docs/04 4.6）。
 *
 * <p>协议：{@code POST {base-url}/embeddings}，请求 {@code {"model":"...","input":["..."]}}，
 * 响应 {@code {"data":[{"index":0,"embedding":[...]}]}}。DeepSeek/OpenAI/Ollama 的
 * {@code /v1/embeddings} 都是这个形状（Ollama 用 bge-m3 时也一样）。
 *
 * <p>为什么要自己写而不用 {@code EmbeddingModel}：本项目不引入
 * {@code spring-ai-starter-vector-store-pgvector}，也就不需要 Spring AI 的向量存储抽象；
 * 直接一个 {@link RestClient} 更薄，且能精确控制超时与错误码映射（失败必须是 80002，
 * 不能变成 500）。
 */
public class RemoteEmbedding implements EmbeddingPort {

    private static final Logger log = LoggerFactory.getLogger(RemoteEmbedding.class);

    /** 单次请求最多带多少条文本：多数服务商上限 2048，这里保守取 10。 */
    private static final int BATCH_SIZE = 10;

    private final RestClient client;
    private final String model;
    private final int dimensions;

    public RemoteEmbedding(String baseUrl, String apiKey, String model, int dimensions) {
        this.model = model;
        this.dimensions = dimensions;
        String root = baseUrl == null || baseUrl.isBlank() ? "https://api.deepseek.com" : baseUrl;
        // 兼容两种写法：给了 .../v1 就用 .../v1/embeddings，没给就补 /v1。
        String normalized = root.endsWith("/") ? root.substring(0, root.length() - 1) : root;
        String embeddingsUrl = normalized.endsWith("/v1")
                ? normalized + "/embeddings"
                : normalized + "/v1/embeddings";
        this.client = RestClient.builder()
                .baseUrl(normalized)
                .defaultHeader("Authorization", "Bearer " + (apiKey == null ? "" : apiKey))
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .build();
        log.info("远端向量化已配置: url={}, model={}, dimensions={}", embeddingsUrl, model, dimensions);
    }

    @Override
    public float[] embed(String text) {
        List<float[]> vectors = embedAll(List.of(text == null ? "" : text));
        return vectors.isEmpty() ? new float[dimensions] : vectors.get(0);
    }

    @Override
    public List<float[]> embedAll(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        List<float[]> result = new ArrayList<>(texts.size());
        for (int start = 0; start < texts.size(); start += BATCH_SIZE) {
            List<String> batch = texts.subList(start, Math.min(start + BATCH_SIZE, texts.size()));
            result.addAll(requestBatch(batch));
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private List<float[]> requestBatch(List<String> batch) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("input", batch);
        Map<String, Object> response;
        try {
            response = client.post()
                    .uri("/v1/embeddings")
                    .body(body)
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {
                    });
        } catch (RestClientException e) {
            log.warn("向量化请求失败: model={}, err={}", model, e.toString());
            throw new BizException(ErrorCode.INDEX_FAILED, "向量化服务调用失败: " + e.getMessage(), null);
        }
        if (response == null || !(response.get("data") instanceof List<?> data) || data.isEmpty()) {
            throw new BizException(ErrorCode.INDEX_FAILED, "向量化服务返回空结果", null);
        }
        List<float[]> vectors = new ArrayList<>(data.size());
        for (Object item : data) {
            if (!(item instanceof Map<?, ?> row) || !(row.get("embedding") instanceof List<?> raw)) {
                throw new BizException(ErrorCode.INDEX_FAILED, "向量化响应结构不符合预期", null);
            }
            float[] vector = new float[raw.size()];
            for (int i = 0; i < raw.size(); i++) {
                Object value = raw.get(i);
                vector[i] = value instanceof Number number ? number.floatValue() : 0f;
            }
            if (vector.length != dimensions) {
                throw new BizException(ErrorCode.INDEX_FAILED,
                        "向量维度不匹配：期望 " + dimensions + "，实际 " + vector.length, null);
            }
            vectors.add(LocalHashEmbedding.l2Normalize(vector));
        }
        return vectors;
    }

    @Override
    public int dimensions() {
        return dimensions;
    }

    @Override
    public String model() {
        return model;
    }

    @Override
    public boolean available() {
        return true;
    }
}
