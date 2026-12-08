package com.procuremate.pr.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

/**
 * 创建/更新需求申请请求体（docs/03 3.5）。
 *
 * <p>PUT 是全量替换：明细以本次请求为准，未出现的行会被删除。
 * {@code deptCode} 不传时回退到当前登录用户的部门。
 */
public record PrRequest(
        @Size(max = 32, message = "部门编码过长") String deptCode,
        LocalDate expectDate,
        @Size(max = 500, message = "备注过长") String remark,
        @Size(max = 16, message = "来源标识过长") String source,
        @NotEmpty(message = "明细不能为空")
        @Valid List<PrLineRequest> lines) {

    /**
     * 明细行。{@code itemCode} 必须在主数据中存在且启用，否则 30003；
     * 单价缺省取物料近 12 个月均价，查不到则为 0。
     */
    public record PrLineRequest(
            @NotBlank(message = "物料编码不能为空") String itemCode,
            @NotBlank(message = "数量不能为空") String qty,
            String estPrice,
            @Size(max = 500, message = "行备注过长") String remark) {
    }
}
