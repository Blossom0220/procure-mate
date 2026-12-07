package com.procuremate.mdm.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;

/**
 * 用户（对应 mdm_user）。
 *
 * <p>注意：{@code visible_categories}（json）与审计字段暂未映射，S1 做数据权限时再补。
 * 只映射必要列可避免 Hibernate validate 时的类型差异。
 */
@Entity
@Table(name = "mdm_user")
@Getter
@Setter
public class MdmUser {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "username", nullable = false)
    private String username;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(name = "real_name", nullable = false)
    private String realName;

    @Column(name = "role", nullable = false)
    private String role;

    @Column(name = "dept_code")
    private String deptCode;

    @Column(name = "is_enabled", nullable = false)
    private Boolean isEnabled;

    @Version
    @Column(name = "version", nullable = false)
    private Integer version;
}
