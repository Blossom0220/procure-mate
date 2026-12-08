package com.procuremate.kb.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;
import java.util.Optional;

/** 知识库文档仓储。 */
public interface KbDocumentRepository
        extends JpaRepository<KbDocument, Long>, JpaSpecificationExecutor<KbDocument> {

    /** 按内容哈希找同文文档：换标题重复上传时复用它，不重复切片。 */
    Optional<KbDocument> findFirstByContentHashAndStatusNot(String contentHash, String status);

    /** 索引状态查询取最新一条任务，按 id 倒序即可（自增且同文档串行写）。 */
    List<KbDocument> findByIdIn(List<Long> ids);
}
