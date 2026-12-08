package com.procuremate.mdm.infra;

import com.procuremate.mdm.domain.MdmCategory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MdmCategoryRepository extends JpaRepository<MdmCategory, Long> {

    Optional<MdmCategory> findByCode(String code);

    List<MdmCategory> findAllByOrderByCodeAsc();

    boolean existsByCode(String code);
}
