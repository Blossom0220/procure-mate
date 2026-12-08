package com.procuremate.common.audit;

import com.procuremate.common.security.AuthPrincipal;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * 审计切面：方法成功返回后写一条 {@code pf_audit_log}。
 *
 * <p>设计要点：
 * <ul>
 *   <li>只记录成功调用（异常由全局异常处理返回，不写审计）；</li>
 *   <li>审计失败不影响业务：捕获异常只打 WARN；</li>
 *   <li>traceId 取自 MDC，userId 取自 SecurityContext（登录接口为空）。</li>
 * </ul>
 */
@Aspect
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class AuditAspect {

    private static final Logger log = LoggerFactory.getLogger(AuditAspect.class);

    private static final String INSERT = """
            insert into pf_audit_log (trace_id, user_id, action, entity_type, entity_id, detail)
            values (?, ?, ?, ?, ?, ?)
            """;

    private final JdbcTemplate jdbcTemplate;
    private final SpelExpressionParser parser = new SpelExpressionParser();
    private final DefaultParameterNameDiscoverer parameterNames = new DefaultParameterNameDiscoverer();

    public AuditAspect(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterReturning(pointcut = "@annotation(audit)", returning = "result")
    public void record(JoinPoint joinPoint, Audit audit, Object result) {
        try {
            StandardEvaluationContext context = new StandardEvaluationContext();
            org.aspectj.lang.reflect.MethodSignature signature =
                    (org.aspectj.lang.reflect.MethodSignature) joinPoint.getSignature();
            String[] names = parameterNames.getParameterNames(signature.getMethod());
            Object[] args = joinPoint.getArgs();
            if (names != null) {
                for (int i = 0; i < names.length && i < args.length; i++) {
                    context.setVariable(names[i], args[i]);
                }
            }
            context.setVariable("result", result);

            String entityId = eval(context, audit.entityId(), "");
            String detail = eval(context, audit.detail(), null);
            String traceId = MDC.get("traceId");
            jdbcTemplate.update(INSERT,
                    traceId == null || traceId.isBlank() ? "unknown" : traceId,
                    currentUserId(),
                    audit.action(),
                    audit.entityType(),
                    entityId,
                    detail);
        } catch (Exception e) {
            log.warn("audit write failed action={} entityType={}: {}",
                    audit.action(), audit.entityType(), e.getMessage());
        }
    }

    private String eval(StandardEvaluationContext context, String expression, String defaultValue) {
        if (expression == null || expression.isBlank()) {
            return defaultValue;
        }
        Object value = parser.parseExpression(expression).getValue(context);
        return value == null ? defaultValue : String.valueOf(value);
    }

    private Long currentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AuthPrincipal principal) {
            return principal.userId();
        }
        return null;
    }
}
