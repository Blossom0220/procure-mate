package com.procuremate.sourcing.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

/**
 * 定标（docs/03 3.6）。
 *
 * <p>{@code unitPrice} 允许客户端回填，服务端会用报价单里的真实单价做校验/覆盖，
 * 避免前端把定标价和报价价改得不一致。
 */
public record AwardRequest(
        @NotEmpty(message = "定标明细不能为空")
        @Valid List<Selection> selections) {

    public record Selection(
            @NotBlank(message = "物料编码不能为空") String itemCode,
            @NotBlank(message = "供应商编码不能为空") String supplierCode,
            String unitPrice,
            String decidedBy,
            String reason) {
    }
}
