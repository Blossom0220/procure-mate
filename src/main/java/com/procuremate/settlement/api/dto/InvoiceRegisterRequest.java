package com.procuremate.settlement.api.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 发票登记入参（docs/03 3.9）。
 *
 * <p>金额含税，{@code taxAmount} 缺省按 0 处理；匹配时的应付口径用 {@code amount - taxAmount}。
 */
public record InvoiceRegisterRequest(
        @NotNull(message = "poId 不能为空") Long poId,

        @NotNull(message = "amount 不能为空")
        @DecimalMin(value = "0.0001", message = "amount 必须大于 0")
        @Digits(integer = 14, fraction = 4, message = "amount 最多 14 位整数、4 位小数")
        BigDecimal amount,

        @DecimalMin(value = "0", message = "taxAmount 不能为负")
        @Digits(integer = 14, fraction = 4, message = "taxAmount 最多 14 位整数、4 位小数")
        BigDecimal taxAmount,

        @NotNull(message = "invoiceDate 不能为空") LocalDate invoiceDate,

        @Size(max = 64, message = "invoiceNo 最长 64 个字符") String invoiceNo) {
}
