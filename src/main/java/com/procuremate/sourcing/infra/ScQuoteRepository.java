package com.procuremate.sourcing.infra;

import com.procuremate.sourcing.domain.ScQuote;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ScQuoteRepository extends JpaRepository<ScQuote, Long> {

    List<ScQuote> findByRfqIdOrderBySupplierCodeAsc(Long rfqId);

    Optional<ScQuote> findByRfqIdAndSupplierCode(Long rfqId, String supplierCode);
}
