package com.procuremate.inbound.api.dto;

/** 库存重建结果（docs/03 3.8：{@code POST /inventory/rebuild}，仅 ADMIN）。 */
public record RebuildResult(int stockRows, int moveRows, int warehouses) {
}
