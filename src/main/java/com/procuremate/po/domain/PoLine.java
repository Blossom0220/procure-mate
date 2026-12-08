package com.procuremate.po.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 采购订单明细（{@code po_line}）。
 *
 * <p>这张表在 V1 里没有 {@code version}/{@code created_at} 等审计列，
 * 所以不能继承 {@code BaseEntity}；{@code received_qty} 的累加在 inbound 过账事务里做。
 */
@Entity
@Table(name = "po_line")
@Getter
@Setter
public class PoLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "po_id", nullable = false)
    private Long poId;

    @Column(name = "line_no", nullable = false)
    private Integer lineNo;

    @Column(name = "item_id", nullable = false)
    private Long itemId;

    @Column(name = "item_code", nullable = false)
    private String itemCode;

    @Column(name = "qty", nullable = false)
    private BigDecimal qty;

    @Column(name = "unit_price", nullable = false)
    private BigDecimal unitPrice;

    @Column(name = "amount", nullable = false)
    private BigDecimal amount;

    @Column(name = "received_qty", nullable = false)
    private BigDecimal receivedQty;

    @Column(name = "expect_date")
    private LocalDate expectDate;
}
