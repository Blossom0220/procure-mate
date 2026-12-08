package com.procuremate.mdm.domain;

import com.procuremate.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 物料（对应 {@code mdm_item}）。
 *
 * <p>注意 {@code code} 是业务唯一键，前端的 {@code /mdm/items/{code}} 一律按编码而非主键访问；
 * 主键只在内部关联（{@code pr_line.item_id} 等）使用。
 */
@Entity
@Table(name = "mdm_item")
@Getter
@Setter
public class MdmItem extends BaseEntity {

    @Column(name = "code", nullable = false)
    private String code;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "spec")
    private String spec;

    @Column(name = "category_code", nullable = false)
    private String categoryCode;

    @Column(name = "unit", nullable = false)
    private String unit;

    @Column(name = "safety_stock", nullable = false)
    private BigDecimal safetyStock;

    @Column(name = "is_enabled", nullable = false)
    private Boolean isEnabled;
}
