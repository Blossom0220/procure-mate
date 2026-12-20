package com.procuremate.sourcing.infra;

import com.procuremate.sourcing.domain.ScRfqLine;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ScRfqLineRepository extends JpaRepository<ScRfqLine, Long> {

    List<ScRfqLine> findByRfqIdOrderByLineNoAsc(Long rfqId);

    /** 列表页批量取行，按询价单 + 行号排好供分组计数。 */
    List<ScRfqLine> findByRfqIdInOrderByRfqIdAscLineNoAsc(List<Long> rfqIds);

    /** 批量删除，理由同 {@code PrLineRepository.deleteByPrId}：避免 flush 时 insert 早于 delete。 */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ScRfqLine l where l.rfqId = :rfqId")
    void deleteByRfqId(@Param("rfqId") Long rfqId);
}
