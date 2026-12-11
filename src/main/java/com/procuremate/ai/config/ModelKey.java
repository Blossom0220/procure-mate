package com.procuremate.ai.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 模型可用性判定（是否配了真实 {@code AI_API_KEY}）。
 *
 * <p>为什么单独抽一个 Bean：{@code AiController} 的健康检查、{@code AiEvalService}
 * 的结构化评测、以及 S3 的结构化场景都要问同一个问题。三处各写一遍
 * {@code apiKey != null && !contains("placeholder")} 迟早会写岔——比如某天把
 * 占位值从 {@code sk-placeholder} 换成 {@code changeme}，只改一处就会
 * "健康检查说配好了、评测说没配"。
 *
 * <p>判定只认"像不像一个真 Key"，不发探测请求：健康检查是给运维看的，
 * 不该因为模型厂商抖动而在页面上闪红。真实连通性由 {@code /ai/health} 里的
 * {@code reachable} 字段在显式探测时给。
 */
@Component
public class ModelKey {

    /** 占位值特征：README 与 compose 里要求填 {@code sk-...}，未填时是 {@code sk-placeholder}。 */
    private static final String PLACEHOLDER_MARK = "placeholder";

    private final String apiKey;

    public ModelKey(@Value("${spring.ai.openai.api-key:}") String apiKey) {
        this.apiKey = apiKey;
    }

    /** 配了真实 Key 才返回 {@code true}。 */
    public boolean configured() {
        return apiKey != null && !apiKey.isBlank() && !apiKey.contains(PLACEHOLDER_MARK);
    }
}
