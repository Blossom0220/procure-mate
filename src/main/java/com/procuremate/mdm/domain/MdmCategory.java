package com.procuremate.mdm.domain;

import com.procuremate.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * 品类（对应 {@code mdm_category}），三级树：{@code ELEC} → {@code ELEC-CAP} → {@code ELEC-CAP-0402}。
 *
 * <p>编码本身就是层级路径，因此不额外维护 {@code path} 字段；
 * 树的组装在 Service 层按 {@code parentCode} 一次查询后内存拼接（品类总量约 20 条）。
 */
@Entity
@Table(name = "mdm_category")
@Getter
@Setter
public class MdmCategory extends BaseEntity {

    @Column(name = "code", nullable = false)
    private String code;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "parent_code")
    private String parentCode;

    @Column(name = "level", nullable = false)
    private Integer level;
}
