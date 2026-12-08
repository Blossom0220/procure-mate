package com.procuremate.sourcing.infra;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 受邀供应商（{@code sc_rfq_supplier}）。
 *
 * <p>这是一张纯关联表（联合主键、无审计字段），用 JdbcTemplate 直接读写，
 * 不引入实体——与 {@code mdm_supplier_category} 的处理保持一致。
 */
@Repository
public class RfqSupplierStore {

    private final JdbcTemplate jdbcTemplate;

    public RfqSupplierStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insertAll(Long rfqId, List<String> supplierCodes) {
        for (String code : supplierCodes) {
            jdbcTemplate.update("insert ignore into sc_rfq_supplier (rfq_id, supplier_code) values (?, ?)",
                    rfqId, code);
        }
    }

    public List<String> codes(Long rfqId) {
        return jdbcTemplate.queryForList(
                "select supplier_code from sc_rfq_supplier where rfq_id = ? order by supplier_code",
                String.class, rfqId);
    }

    public boolean contains(Long rfqId, String supplierCode) {
        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from sc_rfq_supplier where rfq_id = ? and supplier_code = ?",
                Integer.class, rfqId, supplierCode);
        return count != null && count > 0;
    }
}
