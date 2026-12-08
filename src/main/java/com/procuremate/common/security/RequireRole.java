package com.procuremate.common.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 方法级角色校验，配合 {@code @EnableMethodSecurity} 使用。
 *
 * <pre>{@code
 * @RequireRole({"ADMIN", "BUYER_MANAGER"})
 * @PostMapping("/{id}/approve")
 * }</pre>
 *
 * <p>实现见 {@link RoleCheckAspect}：无权限抛 {@code AccessDeniedException}，
 * 由全局异常处理返回 403 + {@code 10003}。
 */
@Documented
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequireRole {

    /** 允许的角色，命中任意一个即通过。 */
    String[] value();
}
