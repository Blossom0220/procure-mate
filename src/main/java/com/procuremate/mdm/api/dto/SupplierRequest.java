package com.procuremate.mdm.api.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

/**
 * 供应商新建/更新请求。{@code categoryCodes} 为可经营品类，更新时传 null 表示不改。
 */
public record SupplierRequest(
        @Size(max = 32) String code,
        @NotBlank @Size(max = 200) String name,
        @Size(max = 64) String contactName,
        @Size(max = 32) String contactPhone,
        @Min(0) @Max(365) Integer paymentTerms,
        @Min(0) @Max(365) Integer leadTimeDays,
        @DecimalMin("0.0") @DecimalMax("5.0") BigDecimal rating,
        Boolean enabled,
        List<String> categoryCodes) {
}
