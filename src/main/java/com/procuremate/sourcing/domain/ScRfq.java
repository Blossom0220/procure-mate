package com.procuremate.sourcing.domain;

import com.procuremate.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** 询价单头（{@code sc_rfq}）。 */
@Entity
@Table(name = "sc_rfq")
@Getter
@Setter
public class ScRfq extends BaseEntity {

    @Column(name = "no", nullable = false)
    private String no;

    @Column(name = "pr_id", nullable = false)
    private Long prId;

    @Column(name = "status", nullable = false)
    private String status;

    @Column(name = "deadline")
    private LocalDateTime deadline;
}
