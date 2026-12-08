package com.procuremate.mdm.api.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 供应商视图（docs/03 3.4，含 {@code categoryCodes}）。
 */
public record SupplierView(
        Long id,
        String code,
        String name,
        String contactName,
        String contactPhone,
        Integer paymentTerms,
        Integer leadTimeDays,
        BigDecimal rating,
        Boolean enabled,
        List<String> categoryCodes) {
}
