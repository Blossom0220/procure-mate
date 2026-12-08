package com.procuremate.po.api.dto;

import jakarta.validation.constraints.NotBlank;

import java.time.LocalDate;

/**
 * 建单请求（docs/03 3.7）：{@code {rfqId | prId, supplierCode}}。
 *
 * <p>两者必须且只能给一个：有定标走 {@code rfqId}（价格取 {@code sc_award}），
 * 没有询价直接下单走 {@code prId}（价格取 {@code pr_line.est_price}）。
 */
public record PoCreateRequest(
        Long rfqId,
        Long prId,
        @NotBlank(message = "supplierCode 不能为空") String supplierCode,
        LocalDate orderDate,
        String remark) {
}
