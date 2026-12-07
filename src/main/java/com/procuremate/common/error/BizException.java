package com.procuremate.common.error;

/**
 * 业务异常。抛出后由 {@link GlobalExceptionHandler} 统一转换为
 * {@code Result{code, message, data, traceId}}，HTTP 状态由 {@link ErrorCode} 决定。
 *
 * <p>用法：
 * <pre>
 * throw new BizException(ErrorCode.PR_STATUS_INVALID, Map.of("currentStatus", po.getStatus()));
 * </pre>
 */
public class BizException extends RuntimeException {

    private final ErrorCode errorCode;
    private final transient Object data;

    public BizException(ErrorCode errorCode) {
        this(errorCode, null, null);
    }

    public BizException(ErrorCode errorCode, Object data) {
        this(errorCode, errorCode.message(), data);
    }

    public BizException(ErrorCode errorCode, String message, Object data) {
        super(message);
        this.errorCode = errorCode;
        this.data = data;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    public Object getData() {
        return data;
    }

    /** 不填充堆栈：业务异常是预期内的流程分支，不需要栈信息。 */
    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }
}
