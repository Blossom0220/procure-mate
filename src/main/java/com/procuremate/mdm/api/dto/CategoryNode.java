package com.procuremate.mdm.api.dto;

import java.util.List;

/**
 * 品类树节点。{@code children} 为空数组而非 null，前端可直接 {@code v-for}。
 */
public record CategoryNode(String code, String name, Integer level, List<CategoryNode> children) {
}
