package com.procuremate.kb.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 索引任务（{@code as_index_task}，V1 建表）。
 *
 * <p><b>不继承 {@link com.procuremate.common.domain.BaseEntity}</b>：这张表没有
 * {@code created_by/updated_by/version} 三列，继承会让 {@code hbm2ddl=validate}
 * 直接报"列不存在"。时间戳自己维护。
 *
 * <p>一个文档可以有多次索引任务（失败重试、换 embedding 模型重建），
 * 因此 {@code document_id} 不是唯一键，查询时按 {@code created_at desc} 取最新一条。
 */
@Getter
@Setter
@Entity
@Table(name = "as_index_task")
public class AsIndexTask {

    /** 任务状态，与 {@code ck_task_status} 一致。 */
    public static final String PENDING = "PENDING";
    public static final String RUNNING = "RUNNING";
    public static final String SUCCESS = "SUCCESS";
    public static final String FAILED = "FAILED";

    /** 阶段，与 {@code ck_task_stage} 一致。 */
    public static final String STAGE_PENDING = "PENDING";
    public static final String STAGE_PARSING = "PARSING";
    public static final String STAGE_CHUNKING = "CHUNKING";
    public static final String STAGE_EMBEDDING = "EMBEDDING";
    public static final String STAGE_DONE = "DONE";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "document_id", nullable = false)
    private Long documentId;

    @Column(name = "status", nullable = false, length = 16)
    private String status = PENDING;

    @Column(name = "stage", nullable = false, length = 16)
    private String stage = STAGE_PENDING;

    /** 0–100，仅用于前端进度条，不保证单调（阶段回退时也允许降）。 */
    @Column(name = "progress", nullable = false)
    private Integer progress = 0;

    @Column(name = "error_msg", length = 1000)
    private String errorMsg;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = LocalDateTime.now();
    }
}
