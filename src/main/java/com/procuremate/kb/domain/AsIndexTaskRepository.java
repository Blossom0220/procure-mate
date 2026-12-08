package com.procuremate.kb.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/** 索引任务仓储。 */
public interface AsIndexTaskRepository extends JpaRepository<AsIndexTask, Long> {

    /** 取某文档最新一次索引任务：id 自增，倒序取第一条即最新。 */
    Optional<AsIndexTask> findFirstByDocumentIdOrderByIdDesc(Long documentId);
}
