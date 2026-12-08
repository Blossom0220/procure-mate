package com.procuremate.common.security;

import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.springframework.core.annotation.Order;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.Arrays;

/**
 * {@link RequireRole} 的实现：方法执行前校验当前用户角色。
 *
 * <p>放在 {@code @Transactional} 之外（{@code @Order(0)}），未授权时不开启事务。
 */
@Aspect
@Component
@Order(0)
public class RoleCheckAspect {

    @Before("@annotation(com.procuremate.common.security.RequireRole)")
    public void check(JoinPoint joinPoint) {
        RequireRole annotation = ((org.aspectj.lang.reflect.MethodSignature) joinPoint.getSignature())
                .getMethod().getAnnotation(RequireRole.class);
        AuthPrincipal principal = CurrentUser.get();
        if (principal == null || Arrays.stream(annotation.value()).noneMatch(r -> r.equals(principal.role()))) {
            throw new AccessDeniedException("role not allowed: " + Arrays.toString(annotation.value()));
        }
    }
}
