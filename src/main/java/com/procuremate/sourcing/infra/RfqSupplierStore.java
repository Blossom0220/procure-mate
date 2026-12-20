package com.procuremate.sourcing.infra;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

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

    /** 列表页一次取回多张询价单的受邀供应商，避免逐单查询。 */
    public Map<Long, List<String>> codesFor(List<Long> rfqIds) {
        if (rfqIds == null || rfqIds.isEmpty()) {
            return Map.of();
        }
        String placeholders = rfqIds.stream().map(id -> "?").collect(Collectors.joining(","));
        Map<Long, List<String>> result = new HashMap<>();
        jdbcTemplate.query(
                "select rfq_id, supplier_code from sc_rfq_supplier where rfq_id in (" + placeholders
                        + ") order by rfq_id, supplier_code",
                rs -> {
                    result.computeIfAbsent(rs.getLong("rfq_id"), k -> new ArrayList<>())
                            .add(rs.getString("supplier_code"));
                },
                rfqIds.toArray());
        return result;
    }

    public boolean contains(Long rfqId, String supplierCode) {
        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from sc_rfq_supplier where rfq_id = ? and supplier_code = ?",
                Integer.class, rfqId, supplierCode);
        return count != null && count > 0;
    }
}
