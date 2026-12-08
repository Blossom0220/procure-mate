package com.procuremate.ai.eval;

import java.util.Locale;

/**
 * golden set 的评测类别。
 *
 * <p>四类的判据完全不同，混在一起看"通过率"没有意义：
 * <ul>
 *   <li>{@link #TOOL} —— 自然语言该被路由到哪个只读工具（确定性规则可评，不需要模型）</li>
 *   <li>{@link #KB} —— 检索能否召回期望文档（依赖 embedding，本地哈希也能评）</li>
 *   <li>{@link #SCENE} —— 该被识别成哪个 AI 场景（确定性规则可评）</li>
 *   <li>{@link #STRUCT} —— 结构化输出字段是否齐全（<b>需要真实模型</b>，无 Key 时跳过）</li>
 * </ul>
 */
public enum EvalCategory {

    TOOL,
    KB,
    SCENE,
    STRUCT;

    /** 宽松解析：大小写不敏感，未知值返回 {@code null}（由调用方决定报错还是忽略）。 */
    public static EvalCategory of(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
