package com.procuremate.mdm.infra;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

/**
 * 供应商-品类关联（{@code mdm_supplier_category}）。
 *
 * <p>纯关系表、无主键、无审计列，用 JdbcTemplate 最直接；
 * 每次整体替换（先删后插），避免增量比对的复杂度。
 */
@Repository
public class SupplierCategoryRepository {

    private final JdbcTemplate jdbcTemplate;

    public SupplierCategoryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<String> findCategoryCodes(String supplierCode) {
        return jdbcTemplate.queryForList(
                "select category_code from mdm_supplier_category where supplier_code = ? order by category_code",
                String.class, supplierCode);
    }

    @Transactional
    public void replace(String supplierCode, Collection<String> categoryCodes) {
        jdbcTemplate.update("delete from mdm_supplier_category where supplier_code = ?", supplierCode);
        if (categoryCodes == null || categoryCodes.isEmpty()) {
            return;
        }
        jdbcTemplate.batchUpdate(
                "insert into mdm_supplier_category (supplier_code, category_code) values (?, ?)",
                categoryCodes.stream()
                        .map(code -> new Object[]{supplierCode, code})
                        .toList());
    }
}
