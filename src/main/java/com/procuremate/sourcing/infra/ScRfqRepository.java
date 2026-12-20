package com.procuremate.sourcing.infra;

import com.procuremate.sourcing.domain.ScRfq;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;
import java.util.Optional;

public interface ScRfqRepository extends JpaRepository<ScRfq, Long>, JpaSpecificationExecutor<ScRfq> {

    Optional<ScRfq> findByNo(String no);

    List<ScRfq> findByPrIdOrderByIdDesc(Long prId);
}
