package com.procuremate.sourcing.infra;

import com.procuremate.sourcing.domain.ScQuoteLine;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ScQuoteLineRepository extends JpaRepository<ScQuoteLine, Long> {

    List<ScQuoteLine> findByQuoteIdOrderByItemCodeAsc(Long quoteId);

    List<ScQuoteLine> findByQuoteIdInOrderByQuoteIdAscItemCodeAsc(List<Long> quoteIds);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ScQuoteLine l where l.quoteId = :quoteId")
    void deleteByQuoteId(@Param("quoteId") Long quoteId);
}
