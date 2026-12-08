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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.List;

/**
 * 用户（对应 mdm_user）。
 *
 * <p>{@code visible_categories} 为可见品类编码数组，null 表示全部可见；
 * 这里用 JPA 的 {@code List<String>} + JSON 映射，S1 做数据权限时直接可用。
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

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "visible_categories")
    private List<String> visibleCategories;

    @Column(name = "is_enabled", nullable = false)
    private Boolean isEnabled;

    @Version
    @Column(name = "version", nullable = false)
    private Integer version;
}
