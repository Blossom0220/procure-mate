package com.procuremate.inbound.infra;

import com.procuremate.inbound.domain.IbReceipt;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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

    /** 收货单列表（配套前端，过滤项均可空；keyword 已是 {@code %kw%} 小写形态）。 */
    @Query("""
            select r from IbReceipt r
            where (:status is null or r.status = :status)
              and (:poId is null or r.poId = :poId)
              and (:warehouseCode is null or r.warehouseCode = :warehouseCode)
              and (:keyword is null or lower(r.no) like :keyword)
            order by r.createdAt desc, r.id desc
            """)
    Page<IbReceipt> search(@Param("status") String status,
                           @Param("poId") Long poId,
                           @Param("warehouseCode") String warehouseCode,
                           @Param("keyword") String keyword,
                           Pageable pageable);
}
