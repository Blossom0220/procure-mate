package com.procuremate.inbound.domain;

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
 * 收货明细（{@code ib_receipt_line}）。
 *
 * <p>不继承 {@code BaseEntity}：该表没有 version / 审计列，硬套基类会让 Hibernate 往不存在的列写值。
 * 表上有 {@code qualified_qty + reject_qty = qty} 的 check 约束，服务层先校验一次再落库，
 * 为的是给前端明确的 {@code 60004} 而不是数据库异常。
 */
@Entity
@Table(name = "ib_receipt_line")
@Getter
@Setter
public class IbReceiptLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "receipt_id", nullable = false)
    private Long receiptId;

    @Column(name = "line_no", nullable = false)
    private Integer lineNo;

    @Column(name = "po_line_id", nullable = false)
    private Long poLineId;

    @Column(name = "item_id", nullable = false)
    private Long itemId;

    @Column(name = "qty", nullable = false)
    private BigDecimal qty;

    @Column(name = "qualified_qty", nullable = false)
    private BigDecimal qualifiedQty;

    @Column(name = "reject_qty", nullable = false)
    private BigDecimal rejectQty;
}
