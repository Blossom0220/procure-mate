package com.procuremate.inbound.domain;

import com.procuremate.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 收货单头（{@code ib_receipt}）。
 *
 * <p>草稿阶段只落单据，不动库存；库存、流水、PO 已收数量都在 {@code post} 的事务里一次性写，
 * 任何一行失败整单回滚（docs/05 5.3「回滚」）。
 */
@Entity
@Table(name = "ib_receipt")
@Getter
@Setter
public class IbReceipt extends BaseEntity {

    @Column(name = "no", nullable = false, length = 32)
    private String no;

    @Column(name = "po_id", nullable = false)
    private Long poId;

    @Column(name = "warehouse_code", nullable = false, length = 32)
    private String warehouseCode;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "received_at")
    private LocalDateTime receivedAt;

    @Column(name = "remark", length = 500)
    private String remark;
}
