package com.procuremate.po.infra;

import com.procuremate.po.domain.PoLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface PoLineRepository extends JpaRepository<PoLine, Long> {

    List<PoLine> findByPoIdOrderByLineNoAsc(Long poId);

    List<PoLine> findByPoIdInOrderByPoIdAscLineNoAsc(Collection<Long> poIds);
}
