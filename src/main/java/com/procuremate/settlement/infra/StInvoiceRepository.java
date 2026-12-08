package com.procuremate.settlement.infra;

import com.procuremate.settlement.domain.StInvoice;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface StInvoiceRepository extends JpaRepository<StInvoice, Long> {

    List<StInvoice> findByPoIdOrderByIdAsc(Long poId);

    Optional<StInvoice> findByNo(String no);
}
