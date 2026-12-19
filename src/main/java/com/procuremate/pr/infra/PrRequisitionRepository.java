package com.procuremate.pr.infra;

import com.procuremate.pr.domain.PrRequisition;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 需求申请仓储。
 *
 * <p>列表查询条件组合较多（status / keyword / deptCode / from / to），
 * 用 {@link JpaSpecificationExecutor} 在服务层拼条件，比在 JPQL 里写一长串
 * {@code :param is null or ...} 更易读，也避免参数类型推断问题。
 */
public interface PrRequisitionRepository
        extends JpaRepository<PrRequisition, Long>, JpaSpecificationExecutor<PrRequisition> {

    Optional<PrRequisition> findByIdAndRequesterId(Long id, Long requesterId);

    /** 周报统计：区间内新建的采购申请数（全部状态）。 */
    long countByCreatedAtGreaterThanEqualAndCreatedAtLessThan(LocalDateTime from, LocalDateTime to);
}
