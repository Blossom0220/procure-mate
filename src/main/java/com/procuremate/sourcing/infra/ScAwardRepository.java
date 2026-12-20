package com.procuremate.sourcing.infra;

import com.procuremate.sourcing.domain.ScAward;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ScAwardRepository extends JpaRepository<ScAward, Long> {

    List<ScAward> findByRfqIdOrderByItemIdAsc(Long rfqId);

    /** 列表页批量取定标数。 */
    List<ScAward> findByRfqIdInOrderByRfqIdAscItemIdAsc(List<Long> rfqIds);

    Optional<ScAward> findByRfqIdAndItemId(Long rfqId, Long itemId);

    boolean existsByRfqIdAndSupplierCode(Long rfqId, String supplierCode);
}
