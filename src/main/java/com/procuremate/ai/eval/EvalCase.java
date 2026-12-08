package com.procuremate.ai.eval;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 评测用例（{@code as_eval_case}，V1 建表 + V8 补 {@code case_no}）。
 *
 * <p><b>不继承 {@code BaseEntity}</b>：这张表只有 {@code created_at}，没有 version 与
 * {@code created_by/updated_*} 审计列。硬套基类会让 Hibernate 校验直接失败。
 */
@Getter
@Setter
@Entity
@Table(name = "as_eval_case")
public class EvalCase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "case_no", length = 16)
    private String caseNo;

    @Column(name = "scene", nullable = false, length = 32)
    private String scene;

    @Column(name = "input_text", nullable = false, columnDefinition = "text")
    private String inputText;

    /** JSON 文本，判据由评测类别决定；这里不解析，交给 Service 逐类解释。 */
    @Column(name = "expected", nullable = false, columnDefinition = "json")
    private String expected;

    /** JSON 数组，首个元素是 {@link EvalCategory}。 */
    @Column(name = "tags", columnDefinition = "json")
    private String tags;

    @Column(name = "created_at", insertable = false, updatable = false)
    private LocalDateTime createdAt;
}
