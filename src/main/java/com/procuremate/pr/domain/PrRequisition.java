package com.procuremate.pr.domain;

import com.procuremate.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 需求申请单头（对应 {@code pr_requisition}）。
 *
 * <p>状态集合与 V1 {@code ck_pr_status} 一致：
 * {@code DRAFT} → {@code SUBMITTED} → {@code APPROVED} / {@code REJECTED}，
 * 下游还有 {@code SOURCING} / {@code ORDERED} / {@code CLOSED}，任何非终态都可 {@code CANCELLED}。
 *
 * <p>金额一律 {@link BigDecimal}，{@code total_amount} 由行金额汇总，不手工填写。
 */
@Entity
@Table(name = "pr_requisition")
@Getter
@Setter
public class PrRequisition extends BaseEntity {

    @Column(name = "no", nullable = false)
    private String no;

    @Column(name = "dept_code", nullable = false)
    private String deptCode;

    @Column(name = "requester_id", nullable = false)
    private Long requesterId;

    @Column(name = "status", nullable = false)
    private String status;

    @Column(name = "expect_date")
    private LocalDate expectDate;

    @Column(name = "total_amount", nullable = false)
    private BigDecimal totalAmount;

    /** 来源：MANUAL（手工）/ AI（自然语言建单），见 docs/03 3.5。 */
    @Column(name = "source", nullable = false)
    private String source;

    @Column(name = "remark")
    private String remark;
}
