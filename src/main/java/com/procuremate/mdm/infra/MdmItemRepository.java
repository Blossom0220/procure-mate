package com.procuremate.mdm.infra;

import com.procuremate.mdm.domain.MdmItem;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface MdmItemRepository extends JpaRepository<MdmItem, Long> {

    Optional<MdmItem> findByCode(String code);

    boolean existsByCode(String code);

    @Query("""
            select i from MdmItem i
            where (:keyword is null or lower(i.code) like :keyword
                   or lower(i.name) like :keyword
                   or lower(i.spec) like :keyword)
              and (:categoryCode is null or i.categoryCode = :categoryCode)
              and (:enabled is null or i.isEnabled = :enabled)
            """)
    Page<MdmItem> search(@Param("keyword") String keyword,
                         @Param("categoryCode") String categoryCode,
                         @Param("enabled") Boolean enabled,
                         Pageable pageable);
}
