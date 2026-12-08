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

/**
 * 询价明细（{@code sc_rfq_line}）。
 *
 * <p>表里只有 {@code item_id}，物料编码/名称/单位都从主数据 join，
 * 与 PR 明细"存快照"的取舍不同：询价单生命周期短且必须在有效物料上比价，
 * 这里反而要跟着主数据走，避免改了物料名后比价表和详情页对不上。
 */
@Entity
@Table(name = "sc_rfq_line")
@Getter
@Setter
public class ScRfqLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rfq_id", nullable = false)
    private Long rfqId;

    @Column(name = "line_no", nullable = false)
    private Integer lineNo;

    @Column(name = "item_id", nullable = false)
    private Long itemId;

    @Column(name = "qty", nullable = false)
    private BigDecimal qty;
}
