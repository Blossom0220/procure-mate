package com.procuremate.common.idempotency;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 幂等过滤器只应存在于 Spring Security 过滤器链中（JWT 之后）。
 *
 * <p>Spring Boot 会把 {@code Filter} 类型的 Bean 自动注册到 Servlet 容器，
 * 若不关闭，过滤器会在安全链之外再跑一次（那次拿不到登录用户）。
 * 这里显式禁用自动注册，仅保留 SecurityConfig 中的 {@code addFilterAfter}。
 */
@Configuration
public class IdempotencyConfig {

    @Bean
    public FilterRegistrationBean<IdempotencyFilter> idempotencyFilterRegistration(
            IdempotencyFilter filter) {
        FilterRegistrationBean<IdempotencyFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}
