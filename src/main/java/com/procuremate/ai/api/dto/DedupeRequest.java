package com.procuremate.ai.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 物料语义去重请求（docs/03 3.11 {@code POST /ai/items/dedupe}）。
 *
 * <p>{@code spec} 允许为空：只有名称时照样能查（"贴片电容"），只是候选更泛；
 * 长度上限 200 与主数据 {@code mdm_item} 的列宽对齐，避免把超长文本喂给模型。
 */
public record DedupeRequest(
        @NotBlank(message = "物料名称不能为空")
        @Size(max = 100, message = "物料名称不超过 100 字")
        String name,

        @Size(max = 200, message = "规格不超过 200 字")
        String spec) {
}
