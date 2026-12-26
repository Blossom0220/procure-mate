package com.procuremate.settlement.infra;

import com.procuremate.settlement.domain.InvoiceStatus;
import com.procuremate.settlement.domain.StInvoice;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface StInvoiceRepository extends JpaRepository<StInvoice, Long> {

    List<StInvoice> findByPoIdOrderByIdAsc(Long poId);

    Optional<StInvoice> findByNo(String no);

    /**
     * 发票列表（配套前端，过滤项均可空；keyword 已是 {@code %kw%} 小写形态，
     * 同时匹配内部单号 {@code no} 与供应商发票号 {@code invoice_no}）。
     */
    @Query("""
            select i from StInvoice i
            where (:status is null or i.status = :status)
              and (:poId is null or i.poId = :poId)
              and (:supplierCode is null or i.supplierCode = :supplierCode)
              and (:keyword is null
                   or lower(i.no) like :keyword
                   or lower(coalesce(i.invoiceNo, '')) like :keyword)
            order by i.createdAt desc, i.id desc
            """)
    Page<StInvoice> search(@Param("status") InvoiceStatus status,
                           @Param("poId") Long poId,
                           @Param("supplierCode") String supplierCode,
                           @Param("keyword") String keyword,
                           Pageable pageable);
}
