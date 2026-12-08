package com.procuremate.mdm.infra;

import com.procuremate.mdm.domain.MdmSupplier;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MdmSupplierRepository extends JpaRepository<MdmSupplier, Long> {

    Optional<MdmSupplier> findByCode(String code);

    boolean existsByCode(String code);

    /**
     * 供应商总量 30 条，全部取出后由 Service 做关键字/启用/品类过滤与分页。
     *
     * <p>不写 JPQL 联表的原因：{@code mdm_supplier_category} 是纯关系表且无主键实体，
     * 为它建实体只为一次筛选不划算；30 条数据内存过滤足够。
     */
    List<MdmSupplier> findAllByOrderByCodeAsc();
}
