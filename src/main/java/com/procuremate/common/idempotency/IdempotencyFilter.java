package com.procuremate.common.idempotency;

import com.procuremate.common.error.ErrorCode;
import com.procuremate.common.security.AuthPrincipal;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.ByteArrayInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;

/**
 * 幂等拦截器（docs/00 1.5.7、docs/07 7.6）。
 *
 * <p>规则：
 * <ul>
 *   <li>只处理带 {@code Idempotency-Key} 的写请求；</li>
 *   <li>以 {@code (userId, path, key)} 为键缓存首次响应 24 小时；</li>
 *   <li>重复请求且请求体一致：回放首次响应；</li>
 *   <li>重复请求但请求体不同：{@code 10007}；</li>
 *   <li>并发重复：先写"处理中"占位记录，只为第一个请求执行业务。</li>
 * </ul>
 *
 * <p>排在安全过滤器之后（{@code @Order(-90)}）以拿到登录用户。
 * 幂等存储故障只告警并放行，不得阻断主链路。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
public class IdempotencyFilter extends OncePerRequestFilter {

    public static final String HEADER = "Idempotency-Key";

    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final IdempotencyRepository repository;

    public IdempotencyFilter(IdempotencyRepository repository) {
        this.repository = repository;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String key = request.getHeader(HEADER);
        String contentType = request.getContentType();
        return !WRITE_METHODS.contains(request.getMethod())
                || key == null || key.isBlank()
                // 此处尚未经过 SecurityContextHolderAwareRequestFilter，request.getUserPrincipal() 为 null，
                // 因此直接查 SecurityContext（JwtAuthenticationFilter 已填充）。
                || com.procuremate.common.security.CurrentUser.get() == null
                // multipart 是流式读取，不能缓存请求体；单据创建均为 JSON
                || (contentType != null && contentType.toLowerCase().startsWith("multipart/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String key = request.getHeader(HEADER).trim();
        long userId = currentUserId(request);
        String path = request.getRequestURI();

        byte[] body = request.getInputStream().readAllBytes();
        String requestHash = sha256(body);

        try {
            Optional<IdempotencyRepository.Record> existing =
                    repository.findFresh(userId, path, key);
            if (existing.isPresent()) {
                IdempotencyRepository.Record record = existing.get();
                if (!record.requestHash().equals(requestHash)) {
                    writeError(response, ErrorCode.DUPLICATE_REQUEST, "同一 Idempotency-Key 的请求体不一致");
                    return;
                }
                if (record.status() == 0) {
                    writeError(response, ErrorCode.DUPLICATE_REQUEST, "同一请求正在处理中，请稍后重试");
                    return;
                }
                replay(response, record);
                return;
            }

            if (!repository.reserve(userId, path, key, requestHash)) {
                // 并发窗口内被别的请求抢先占位：按"正在处理"处理
                writeError(response, ErrorCode.DUPLICATE_REQUEST, "同一请求正在处理中，请稍后重试");
                return;
            }
        } catch (Exception e) {
            logger.warn("idempotency check failed, passing through", e);
            chain.doFilter(new RequestWrapper(request, body), response);
            return;
        }

        ContentCachingResponseWrapper wrapped = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(new RequestWrapper(request, body), wrapped);
        } catch (ServletException | IOException | RuntimeException e) {
            repository.delete(userId, path, key);
            throw e;
        }

        try {
            byte[] responseBody = wrapped.getContentAsByteArray();
            if (wrapped.getStatus() >= 500) {
                // 服务端错误不缓存：否则客户端重试会一直拿到同一个 500
                repository.delete(userId, path, key);
            } else {
                repository.complete(userId, path, key, wrapped.getStatus(),
                        new String(responseBody, StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            logger.warn("idempotency complete failed", e);
        } finally {
            wrapped.copyBodyToResponse();
        }
    }

    private void replay(HttpServletResponse response, IdempotencyRepository.Record record) throws IOException {
        response.setStatus(record.status());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(record.body());
    }

    private void writeError(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        response.setStatus(code.httpStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        String traceId = org.slf4j.MDC.get("traceId");
        response.getWriter().write("{\"code\":\"" + code.code() + "\",\"message\":\"" + message
                + "\",\"data\":null,\"traceId\":\"" + (traceId == null ? "" : traceId) + "\"}");
    }

    private long currentUserId(HttpServletRequest request) {
        AuthPrincipal principal = com.procuremate.common.security.CurrentUser.get();
        return principal == null ? 0L : principal.userId();
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 请求体已被读取，重新包一层供后续 MVC 读取。 */
    private static final class RequestWrapper extends jakarta.servlet.http.HttpServletRequestWrapper {
        private final byte[] body;

        RequestWrapper(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public jakarta.servlet.ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new jakarta.servlet.ServletInputStream() {
                @Override
                public int read() {
                    return in.read();
                }

                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(jakarta.servlet.ReadListener listener) {
                    // 同步读取，无需实现
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(new ByteArrayInputStream(body), StandardCharsets.UTF_8));
        }
    }
}
