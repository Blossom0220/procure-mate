package com.procuremate.inbound.infra;

import com.procuremate.inbound.domain.IbReceiptLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface IbReceiptLineRepository extends JpaRepository<IbReceiptLine, Long> {

    List<IbReceiptLine> findByReceiptIdOrderByLineNoAsc(Long receiptId);

    List<IbReceiptLine> findByReceiptIdInOrderByReceiptIdAscLineNoAsc(List<Long> receiptIds);

    void deleteByReceiptId(Long receiptId);
}
