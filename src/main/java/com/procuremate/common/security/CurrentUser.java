package com.procuremate.common.security;

import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 当前登录用户读取工具。
 *
 * <p>业务层不直接依赖 Spring Security 的 Authentication 细节，
 * 统一从这里取 {@link AuthPrincipal}；未登录（如定时任务）返回 null。
 */
public final class CurrentUser {

    private CurrentUser() {
    }

    public static AuthPrincipal get() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AuthPrincipal principal) {
            return principal;
        }
        return null;
    }

    public static Long id() {
        AuthPrincipal principal = get();
        return principal == null ? null : principal.userId();
    }

    public static String username() {
        AuthPrincipal principal = get();
        return principal == null ? "system" : principal.username();
    }

    public static String deptCode() {
        AuthPrincipal principal = get();
        return principal == null ? null : principal.deptCode();
    }

    public static boolean hasRole(String role) {
        return role.equals(get() == null ? null : get().role());
    }
}
