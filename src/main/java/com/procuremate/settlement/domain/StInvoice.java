package com.procuremate.settlement.domain;

import com.procuremate.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 发票（docs/02 {@code st_invoice}）。
 *
 * <p>{@code supplier_code} 由订单推导：登记体里没有供应商，发票的供应商必然是 PO 的供应商。
 */
@Entity
@Table(name = "st_invoice")
@Getter
@Setter
public class StInvoice extends BaseEntity {

    @Column(name = "no", nullable = false, unique = true, length = 32)
    private String no;

    /** 供应商发票号（V5 迁移补列）。 */
    @Column(name = "invoice_no", length = 64)
    private String invoiceNo;

    @Column(name = "supplier_code", nullable = false, length = 32)
    private String supplierCode;

    @Column(name = "po_id")
    private Long poId;

    @Column(name = "amount", nullable = false, precision = 18, scale = 4)
    private BigDecimal amount;

    @Column(name = "tax_amount", nullable = false, precision = 18, scale = 4)
    private BigDecimal taxAmount;

    @Column(name = "invoice_date", nullable = false)
    private LocalDate invoiceDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private InvoiceStatus status;
}
