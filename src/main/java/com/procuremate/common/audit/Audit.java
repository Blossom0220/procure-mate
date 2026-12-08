package com.procuremate.common.audit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记需要写 {@code pf_audit_log} 的业务方法（状态流转、AI 调用等）。
 *
 * <p>由 {@link AuditAspect} 在方法成功返回后写入；方法抛异常则不写。
 * {@code entityId} 与 {@code detail} 支持 SpEL，可用 {@code #result} 引用返回值：
 *
 * <pre>{@code
 * @Audit(action = "PR_SUBMIT", entityType = "PR", entityId = "#result.data.id")
 * }</pre>
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Audit {

    /** 动作，如 PR_SUBMIT / PO_APPROVE / AUTH_LOGIN。 */
    String action();

    /** 实体类型，如 PR / PO / USER。 */
    String entityType();

    /** 实体 ID 的 SpEL 表达式，留空则写空串。 */
    String entityId() default "";

    /** 附加信息的 SpEL 表达式，结果需为 JSON 字符串；留空则写 null。 */
    String detail() default "";
}
