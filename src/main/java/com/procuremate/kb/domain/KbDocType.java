package com.procuremate.kb.domain;

/**
 * 知识库文档类型（{@code kb_document.doc_type} 的 check 约束枚举）。
 *
 * <p>切片策略按类型不同（docs/04 4.6 表）：制度按「章—条」、合同按条款、资质整份、
 * 报价按行、案例按单据。类型因此不只是标签，还决定 {@code KbChunker} 的窗口大小。
 */
public enum KbDocType {

    /** 制度文件：采购管理办法、验收规范等，长文、按章节切。 */
    POLICY("policy", "制度"),

    /** 合同：框架合同、补充协议，按条款切，条款之间不重叠。 */
    CONTRACT("contract", "合同"),

    /** 资质：营业执照、ISO 证书，整份/整页切。 */
    CERT("cert", "资质"),

    /** 报价单：按行项目切，一行一个切片。 */
    QUOTE("quote", "报价单"),

    /** 案例：历史纠纷、索赔记录，按单据切。 */
    CASE("case", "案例");

    private final String code;
    private final String label;

    KbDocType(String code, String label) {
        this.code = code;
        this.label = label;
    }

    public String code() {
        return code;
    }

    public String label() {
        return label;
    }

    /**
     * 解析类型码，未注册返回 {@code null}（由调用方映射为 10001）。
     *
     * <p>大小写不敏感：前端传 {@code POLICY} 与 {@code policy} 等价。
     */
    public static KbDocType of(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.strip().toLowerCase();
        for (KbDocType type : values()) {
            if (type.code.equals(normalized)) {
                return type;
            }
        }
        return null;
    }
}
