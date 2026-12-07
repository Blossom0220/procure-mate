package com.procuremate.common.api;

import org.slf4j.MDC;

/**
 * 统一响应体。所有 HTTP 接口（SSE 除外）都返回此结构。
 *
 * <pre>
 * { "code": "0", "message": "ok", "data": {...}, "traceId": "a1b2c3d4e5f6" }
 * </pre>
 */
public record Result<T>(String code, String message, T data, String traceId) {

    public static final String TRACE_ID = "traceId";

    public static <T> Result<T> ok(T data) {
        return new Result<>("0", "ok", data, MDC.get(TRACE_ID));
    }

    public static Result<Void> ok() {
        return ok(null);
    }

    public static <T> Result<T> fail(String code, String message) {
        return fail(code, message, null);
    }

    public static <T> Result<T> fail(String code, String message, T data) {
        return new Result<>(code, message, data, MDC.get(TRACE_ID));
    }
}
