package com.procuremate.common.error;

import com.procuremate.common.api.Result;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.servlet.NoHandlerFoundException;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * 全局异常处理。映射规则见 docs/07 第 7.3 节。
 *
 * <p>原则：业务失败不抛 500；未预期异常只向客户端暴露 traceId，堆栈只进日志。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<Result<Object>> handleBiz(BizException e, HttpServletRequest req) {
        ErrorCode ec = e.getErrorCode();
        log.warn("biz error code={} path={} msg={}", ec.code(), req.getRequestURI(), e.getMessage());
        return ResponseEntity.status(ec.httpStatus()).body(Result.fail(ec.code(), e.getMessage(), e.getData()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Object>> handleValid(MethodArgumentNotValidException e) {
        List<Map<String, String>> errors = e.getBindingResult().getFieldErrors().stream()
                .map(f -> Map.of("field", f.getField(), "message", defaultMessage(f)))
                .toList();
        ErrorCode ec = ErrorCode.PARAM_INVALID;
        return ResponseEntity.status(ec.httpStatus()).body(Result.fail(ec.code(), ec.message(), errors));
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<Result<Object>> handleOptimistic(OptimisticLockingFailureException e) {
        ErrorCode ec = ErrorCode.OPTIMISTIC_LOCK;
        return ResponseEntity.status(ec.httpStatus()).body(Result.fail(ec.code(), ec.message()));
    }

    /** 请求体不是合法 JSON 或日期等字段格式错误：统一按参数错误返回，避免落成 500。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Object>> handleUnreadable(HttpMessageNotReadableException e) {
        ErrorCode ec = ErrorCode.PARAM_INVALID;
        return ResponseEntity.status(ec.httpStatus()).body(Result.fail(ec.code(), "请求体格式错误"));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Result<Object>> handleDenied(AccessDeniedException e) {
        ErrorCode ec = ErrorCode.FORBIDDEN;
        return ResponseEntity.status(ec.httpStatus()).body(Result.fail(ec.code(), ec.message()));
    }

    @ExceptionHandler({NoSuchElementException.class, NoHandlerFoundException.class, NoResourceFoundException.class})
    public ResponseEntity<Result<Object>> handleNotFound(Exception e) {
        ErrorCode ec = ErrorCode.NOT_FOUND;
        return ResponseEntity.status(ec.httpStatus()).body(Result.fail(ec.code(), ec.message()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Result<Object>> handleUpload(MaxUploadSizeExceededException e) {
        ErrorCode ec = ErrorCode.FILE_TOO_LARGE;
        return ResponseEntity.status(ec.httpStatus()).body(Result.fail(ec.code(), ec.message()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Object>> handleOther(Exception e, HttpServletRequest req) {
        log.error("unexpected error path={}", req.getRequestURI(), e);
        return ResponseEntity.internalServerError().body(Result.fail("10000", "服务内部错误"));
    }

    private String defaultMessage(FieldError f) {
        return f.getDefaultMessage() == null ? "invalid" : f.getDefaultMessage();
    }
}
