package com.procuremate.po.domain;

import com.procuremate.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 采购订单头（{@code po_order}）。 */
@Entity
@Table(name = "po_order")
@Getter
@Setter
public class PoOrder extends BaseEntity {

    @Column(name = "no", nullable = false)
    private String no;

    @Column(name = "supplier_code", nullable = false)
    private String supplierCode;

    @Column(name = "pr_id")
    private Long prId;

    @Column(name = "rfq_id")
    private Long rfqId;

    @Column(name = "status", nullable = false)
    private String status;

    @Column(name = "order_date", nullable = false)
    private LocalDate orderDate;

    @Column(name = "total_amount", nullable = false)
    private BigDecimal totalAmount;

    @Column(name = "currency", nullable = false)
    private String currency;

    @Column(name = "payment_terms", nullable = false)
    private Integer paymentTerms;

    @Column(name = "source", nullable = false)
    private String source;

    @Column(name = "remark")
    private String remark;
}
