package com.procuremate.po.infra;

import com.procuremate.po.domain.PoOrder;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface PoOrderRepository extends JpaRepository<PoOrder, Long>, JpaSpecificationExecutor<PoOrder> {

    Optional<PoOrder> findByNo(String no);

    /** 同一来源（RFQ/PR）+ 供应商的未取消订单，用于挡住重复下单。 */
    List<PoOrder> findByRfqIdAndSupplierCodeAndStatusNot(Long rfqId, String supplierCode, String status);

    List<PoOrder> findByPrIdAndSupplierCodeAndStatusNot(Long prId, String supplierCode, String status);

    /**
     * 周报统计：区间内新建且非草稿/非取消的采购订单金额合计。
     * 与价格统计同口径排除 {@code DRAFT/CANCELLED}；无数据时返回 {@code null}，由调用方按 0 处理。
     */
    @Query("select sum(o.totalAmount) from PoOrder o "
            + "where o.createdAt >= :from and o.createdAt < :to "
            + "and o.status <> 'DRAFT' and o.status <> 'CANCELLED'")
    BigDecimal sumEffectiveAmount(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);
}
