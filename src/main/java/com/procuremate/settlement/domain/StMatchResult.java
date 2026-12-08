package com.procuremate.settlement.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 三单匹配结果（docs/02 {@code st_match_result}）。
 *
 * <p>该表只有 {@code created_at}、没有版本与更新人，所以不继承 {@code BaseEntity}：
 * 匹配结果是"每次触发写一条"的流水，不做原地更新。
 */
@Entity
@Table(name = "st_match_result")
@Getter
@Setter
public class StMatchResult {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "invoice_id", nullable = false)
    private Long invoiceId;

    @Column(name = "po_id", nullable = false)
    private Long poId;

    @Enumerated(EnumType.STRING)
    @Column(name = "result", nullable = false, length = 32)
    private MatchResult result;

    /** JSON 数组字符串，形如 [{itemCode,poQty,grQty,invoicedQty,diffQty}]。 */
    @Column(name = "diff_detail", columnDefinition = "json")
    private String diffDetail;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
