package com.procuremate.inbound.infra;

import com.procuremate.inbound.domain.IbReceipt;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface IbReceiptRepository extends JpaRepository<IbReceipt, Long> {

    Optional<IbReceipt> findByNo(String no);

    /**
     * 过账前独占锁住收货单行：两笔并发过账串行化，后到的一笔重读状态后必然看到 POSTED 并被 60003 挡下，
     * 避免"双写库存"。
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from IbReceipt r where r.id = :id")
    Optional<IbReceipt> lockById(@Param("id") Long id);

    List<IbReceipt> findByPoId(Long poId);

    List<IbReceipt> findByPoIdAndStatus(Long poId, String status);

    List<IbReceipt> findByPoIdInAndStatus(List<Long> poIds, String status);
}
