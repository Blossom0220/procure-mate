package com.procuremate.settlement.infra;

import com.procuremate.settlement.domain.StMatchResult;
import com.procuremate.settlement.domain.MatchResult;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface StMatchResultRepository extends JpaRepository<StMatchResult, Long> {

    List<StMatchResult> findByInvoiceIdOrderByIdDesc(Long invoiceId);

    /**
     * 列表页批量取每张发票的最近匹配结果：按 id 倒序返回，调用方用 {@code putIfAbsent} 取
     * 每张发票的第一条，避免逐行查询造成 N+1。
     */
    List<StMatchResult> findByInvoiceIdInOrderByIdDesc(List<Long> invoiceIds);

    /** 周报统计：区间内产生的三单匹配差异记录数（结果不是 MATCHED）。 */
    @Query("select count(m) from StMatchResult m "
            + "where m.result <> :matched and m.createdAt >= :from and m.createdAt < :to")
    long countDiffs(@Param("matched") MatchResult matched,
                    @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);
}
