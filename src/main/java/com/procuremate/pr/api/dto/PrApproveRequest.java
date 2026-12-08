package com.procuremate.pr.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 审批请求（docs/03 3.5）：{@code { "decision": "APPROVE"|"REJECT", "comment": "同意" }}。
 *
 * <p>{@code REJECT} 时 {@code comment} 必填，服务层抛 30004。
 */
public record PrApproveRequest(
        @NotBlank(message = "决策不能为空") String decision,
        @Size(max = 500, message = "意见过长") String comment) {
}
