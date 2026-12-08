package com.procuremate.kb.domain;

import com.procuremate.common.domain.BaseEntity;
import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;

/**
 * 知识库文档元数据（{@code kb_document}，V1 建表）。
 *
 * <p><b>这张表有两个"版本"列，容易踩坑</b>：
 * <ul>
 *   <li>{@code row_version}：乐观锁，交给 {@link BaseEntity} 的 {@code @Version}，
 *       因此用 {@code @AttributeOverride} 把列名改写成 {@code row_version}；</li>
 *   <li>{@code version}：业务版本号（同一份制度换版后 +1），默认 1，
 *       由业务写入一次后不再变，所以映射成只读字段 {@link #docVersion}。</li>
 * </ul>
 *
 * <p>切片正文**不在这里**：分片与向量都在 PostgreSQL 的 {@code vec_chunk}，
 * 这里只留 {@code chunk_count} 冗余统计（docs/02「知识库文档」注释）。跨库不能 JOIN，
 * 检索出 chunk 后要拿 {@code document_id} 回 MySQL 批量补标题与状态。
 */
@Getter
@Setter
@Entity
@Table(name = "kb_document")
@AttributeOverride(name = "version", column = @Column(name = "row_version", nullable = false))
public class KbDocument extends BaseEntity {

    @Column(name = "title", nullable = false, length = 200)
    private String title;

    /** 取值见 {@link KbDocType}。 */
    @Column(name = "doc_type", nullable = false, length = 32)
    private String docType;

    /** 供应商维度：合同、报价单、资质才有，制度类为 null。 */
    @Column(name = "supplier_code", length = 32)
    private String supplierCode;

    /** 品类维度：用于按用户可见品类过滤召回。 */
    @Column(name = "category_code", length = 32)
    private String categoryCode;

    /**
     * 业务版本号（列 {@code version}，默认 1）。
     *
     * <p>只读映射：该列与 {@link BaseEntity} 的乐观锁字段同名冲突，若可写会让
     * Hibernate 在 update 时把它当成乐观锁列一起比对；实际语义是"文档第几版"，
     * 由 {@code KbService} 在新建时显式写入，之后不参与并发控制。
     */
    @Column(name = "version", nullable = false, insertable = false, updatable = false)
    private Integer docVersion;

    /** 正文 SHA-256，用于去重与"同内容换标题不重复索引"。 */
    @Column(name = "content_hash", nullable = false, length = 64)
    private String contentHash;

    /** 取值见 {@link KbDocStatus}。 */
    @Column(name = "status", nullable = false, length = 16)
    private String status = KbDocStatus.INDEXING;

    /** 生效日，空表示不限制。 */
    @Column(name = "valid_from")
    private LocalDate validFrom;

    /** 失效日，空表示长期有效；早于今天即视为 EXPIRED。 */
    @Column(name = "valid_to")
    private LocalDate validTo;

    /** 原始文件 id，指向 {@code pf_file}；纯文本导入时为 null。 */
    @Column(name = "file_id")
    private Long fileId;

    /** 分片数冗余统计，真实数据在 PG {@code vec_chunk}。 */
    @Column(name = "chunk_count", nullable = false)
    private Integer chunkCount = 0;

    /** IDLE / EDITING：在线编辑占用标记，防止两人同时改同一份制度。 */
    @Column(name = "editing_status", nullable = false, length = 16)
    private String editingStatus = "IDLE";
}
