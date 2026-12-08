package com.procuremate.ai;

/**
 * 场景枚举（docs/04 4.5、docs/03 3.11）。
 *
 * <p>限制：
 * <ol>
 *   <li>只被 AI 包自身使用，业务模块不 import（docs/04 4.2 铁律）；</li>
 *   <li>形状对齐 PromptLoader：保证每个枚举项有且仅有一个模板文件；</li>
 *   <li>形状对齐场景白名单：未列出的 {@code scene} 一律返回 {@code 90009}。</li>
 * </ol>
 */
public enum AiScene {

    GENERAL("general-system", "通用对话"),
    PR_DRAFT("pr-draft", "自然语言建申请"),
    ITEM_DEDUPE("item-dedupe", "物料语义去重"),
    SOURCING_RECOMMEND("sourcing-recommend", "智能比价"),
    ANOMALY_EXPLAIN("anomaly-explain", "异常解释"),
    QUOTE_OCR("quote-ocr", "报价单识别"),
    KB_QA("kb-qa", "合同制度问答"),
    WEEKLY_REPORT("weekly-report", "周报生成");

    private final String promptName;
    private final String label;

    AiScene(String promptName, String label) {
        this.promptName = promptName;
        this.label = label;
    }

    /** 模板文件名（不含 {@code .st} 后缀）。 */
    public String promptName() {
        return promptName;
    }

    public String label() {
        return label;
    }

    /**
     * 解析场景码，未注册返回 {@code null}（由调用方映射为 {@code 90009}）。
     *
     * <p>大小写不敏感：前端传 {@code general} 与 {@code GENERAL} 等价。
     */
    public static AiScene of(String code) {
        if (code == null) {
            return null;
        }
        String normalized = code.strip().toUpperCase();
        for (AiScene scene : values()) {
            if (scene.name().equals(normalized)) {
                return scene;
            }
        }
        return null;
    }
}
