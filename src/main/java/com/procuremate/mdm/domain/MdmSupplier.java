package com.procuremate.mdm.domain;

import com.procuremate.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 供应商（对应 {@code mdm_supplier}）。
 *
 * <p>供应商与品类的多对多关系单独存放于 {@code mdm_supplier_category}（无主键实体，
 * 用 {@code JdbcTemplate} 读写），因此这里不建 {@code @ManyToMany}
 * —— 关系表没有独立主键，映射成实体反而增加无谓的对象图。
 */
@Entity
@Table(name = "mdm_supplier")
@Getter
@Setter
public class MdmSupplier extends BaseEntity {

    @Column(name = "code", nullable = false)
    private String code;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "contact_name")
    private String contactName;

    @Column(name = "contact_phone")
    private String contactPhone;

    /** 账期天数 */
    @Column(name = "payment_terms", nullable = false)
    private Integer paymentTerms;

    @Column(name = "lead_time_days", nullable = false)
    private Integer leadTimeDays;

    @Column(name = "rating", nullable = false)
    private BigDecimal rating;

    @Column(name = "is_enabled", nullable = false)
    private Boolean isEnabled;
}
