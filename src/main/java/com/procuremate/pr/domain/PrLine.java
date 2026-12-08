package com.procuremate.pr.domain;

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
 * 需求申请明细（对应 {@code pr_line}）。
 *
 * <p>与单头不同，这张表在 V1 里没有 {@code created_at/version} 等审计列，
 * 明细行由单头整体替换（PUT 全量替换），因此不需要独立乐观锁。
 *
 * <p>{@code item_code}/{@code item_name}/{@code unit} 是建单时对物料主数据的**快照**：
 * 物料后续改名不影响历史单据，这也是采购单据的通用做法。
 */
@Entity
@Table(name = "pr_line")
@Getter
@Setter
public class PrLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pr_id", nullable = false)
    private Long prId;

    @Column(name = "line_no", nullable = false)
    private Integer lineNo;

    @Column(name = "item_id", nullable = false)
    private Long itemId;

    @Column(name = "item_code", nullable = false)
    private String itemCode;

    @Column(name = "item_name", nullable = false)
    private String itemName;

    @Column(name = "qty", nullable = false)
    private BigDecimal qty;

    @Column(name = "unit", nullable = false)
    private String unit;

    @Column(name = "est_price", nullable = false)
    private BigDecimal estPrice;

    @Column(name = "amount", nullable = false)
    private BigDecimal amount;

    @Column(name = "remark")
    private String remark;
}
