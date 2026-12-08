package com.procuremate.sourcing.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 定标结果（{@code sc_award}），{@code (rfq_id, item_id)} 唯一。
 *
 * <p>不继承 {@code BaseEntity}：这张表没有 {@code version/updated_at}，
 * 定标是一次性事实，改了应当留痕而不是静默覆盖（覆盖只发生在同一物料重新定标）。
 */
@Entity
@Table(name = "sc_award")
@Getter
@Setter
public class ScAward {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rfq_id", nullable = false)
    private Long rfqId;

    @Column(name = "item_id", nullable = false)
    private Long itemId;

    @Column(name = "supplier_code", nullable = false)
    private String supplierCode;

    @Column(name = "unit_price", nullable = false)
    private BigDecimal unitPrice;

    @Column(name = "score")
    private BigDecimal score;

    @Column(name = "reason")
    private String reason;

    @Column(name = "decided_by", nullable = false)
    private String decidedBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "created_by", nullable = false)
    private String createdBy;
}
