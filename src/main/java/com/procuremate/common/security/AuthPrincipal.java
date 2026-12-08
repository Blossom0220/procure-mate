package com.procuremate.common.security;

import java.util.List;

/**
 * 登录态主体。由 JWT 解析得到，放入 SecurityContext 的 principal。
 *
 * @param userId            用户 ID
 * @param username          登录名
 * @param role              ADMIN / BUYER_MANAGER / BUYER / WAREHOUSE
 * @param deptCode          部门编码，可为 null
 * @param visibleCategories 可见品类编码，null 或空表示全部可见（数据权限）
 */
public record AuthPrincipal(Long userId, String username, String role, String deptCode,
                            List<String> visibleCategories) {

    public AuthPrincipal(Long userId, String username, String role, String deptCode) {
        this(userId, username, role, deptCode, null);
    }

    /** 可见品类为 null/空表示不限制。 */
    public boolean canSeeCategory(String categoryCode) {
        if (visibleCategories == null || visibleCategories.isEmpty()) {
            return true;
        }
        return categoryCode != null
                && visibleCategories.stream().anyMatch(categoryCode::startsWith);
    }
}
