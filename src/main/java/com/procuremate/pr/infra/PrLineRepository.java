package com.procuremate.pr.infra;

import com.procuremate.pr.domain.PrLine;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface PrLineRepository extends JpaRepository<PrLine, Long> {

    List<PrLine> findByPrIdOrderByLineNoAsc(Long prId);

    /** 列表页批量取明细，避免每行一次查询。 */
    List<PrLine> findByPrIdInOrderByPrIdAscLineNoAsc(List<Long> prIds);

    /**
     * 整单删除明细。
     *
     * <p>必须是批量 delete（{@code delete from ...}）而不是派生删除：派生删除是
     * "先查后逐条 remove"，而 Hibernate 在同一次 flush 里**先执行 insert 再执行 delete**，
     * 编辑时新旧行会在 {@code uk_pr_line(pr_id, line_no)} 上撞车。
     * {@code flushAutomatically} 保证删除先落到数据库。
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from PrLine l where l.prId = :prId")
    void deleteByPrId(@Param("prId") Long prId);
}
