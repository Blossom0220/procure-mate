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

/** 报价明细（{@code sc_quote_line}）；{@code amount = unitPrice × qty}。 */
@Entity
@Table(name = "sc_quote_line")
@Getter
@Setter
public class ScQuoteLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "quote_id", nullable = false)
    private Long quoteId;

    @Column(name = "item_id", nullable = false)
    private Long itemId;

    @Column(name = "item_code", nullable = false)
    private String itemCode;

    @Column(name = "unit_price", nullable = false)
    private BigDecimal unitPrice;

    @Column(name = "qty", nullable = false)
    private BigDecimal qty;

    @Column(name = "amount", nullable = false)
    private BigDecimal amount;

    @Column(name = "lead_time_days")
    private Integer leadTimeDays;
}
