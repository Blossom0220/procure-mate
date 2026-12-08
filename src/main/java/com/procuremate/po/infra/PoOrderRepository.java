package com.procuremate.po.infra;

import com.procuremate.po.domain.PoOrder;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;
import java.util.Optional;

public interface PoOrderRepository extends JpaRepository<PoOrder, Long>, JpaSpecificationExecutor<PoOrder> {

    Optional<PoOrder> findByNo(String no);

    /** 同一来源（RFQ/PR）+ 供应商的未取消订单，用于挡住重复下单。 */
    List<PoOrder> findByRfqIdAndSupplierCodeAndStatusNot(Long rfqId, String supplierCode, String status);

    List<PoOrder> findByPrIdAndSupplierCodeAndStatusNot(Long prId, String supplierCode, String status);
}
