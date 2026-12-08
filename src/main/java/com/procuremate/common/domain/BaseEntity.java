package com.procuremate.common.domain;

import jakarta.persistence.Column;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Transient;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 业务实体基类：主键、乐观锁版本、审计字段。
 *
 * <p>约定与 V1 建表脚本一致：
 * <ul>
 *   <li>主键自增 {@code bigint}</li>
 *   <li>{@code version int not null default 0}；并发修改由 Hibernate 抛
 *       {@code OptimisticLockingFailureException}，全局映射为 {@code 10006}</li>
 *   <li>{@code created_at/created_by/updated_at/updated_by} 在 {@code @PrePersist}
 *       与 {@code @PreUpdate} 中填充，业务代码不手工赋值</li>
 * </ul>
 *
 * <p>{@code created_by} 在 V1 中是 {@code not null}，无登录态（Flyway、定时任务）回退 {@code system}。
 */
@MappedSuperclass
@Getter
@Setter
public abstract class BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    @Column(name = "version", nullable = false)
    private Integer version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "created_by", nullable = false, updatable = false)
    private String createdBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "updated_by", nullable = false)
    private String updatedBy;

    @PrePersist
    void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        String user = currentUser();
        this.createdAt = now;
        this.createdBy = user;
        this.updatedAt = now;
        this.updatedBy = user;
        if (this.version == null) {
            this.version = 0;
        }
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = LocalDateTime.now();
        this.updatedBy = currentUser();
    }

    @Transient
    public boolean isNew() {
        return id == null;
    }

    private static String currentUser() {
        try {
            String username = com.procuremate.common.security.CurrentUser.username();
            return username == null || username.isBlank() ? "system" : username;
        } catch (RuntimeException e) {
            return "system";
        }
    }
}
