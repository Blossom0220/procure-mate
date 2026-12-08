package com.procuremate.sourcing.domain;

import com.procuremate.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 供应商报价（{@code sc_quote}），同一 RFQ + 供应商唯一。 */
@Entity
@Table(name = "sc_quote")
@Getter
@Setter
public class ScQuote extends BaseEntity {

    @Column(name = "rfq_id", nullable = false)
    private Long rfqId;

    @Column(name = "supplier_code", nullable = false)
    private String supplierCode;

    @Column(name = "status", nullable = false)
    private String status;

    @Column(name = "valid_until")
    private LocalDate validUntil;

    @Column(name = "total_amount", nullable = false)
    private BigDecimal totalAmount;

    @Column(name = "lead_time_days")
    private Integer leadTimeDays;

    @Column(name = "source", nullable = false)
    private String source;

    @Column(name = "file_id")
    private Long fileId;
}
