package com.procuremate.settlement.infra;

import com.procuremate.settlement.domain.StMatchResult;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface StMatchResultRepository extends JpaRepository<StMatchResult, Long> {

    List<StMatchResult> findByInvoiceIdOrderByIdDesc(Long invoiceId);
}
