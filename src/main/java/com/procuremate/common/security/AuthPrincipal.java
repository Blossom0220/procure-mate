package com.procuremate.common.security;

/**
 * 登录态主体。由 JWT 解析得到，放入 SecurityContext 的 principal。
 *
 * @param userId   用户 ID
 * @param username 登录名
 * @param role     ADMIN / BUYER_MANAGER / BUYER / WAREHOUSE
 * @param deptCode 部门编码，可为 null
 */
public record AuthPrincipal(Long userId, String username, String role, String deptCode) {
}
