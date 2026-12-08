package com.procuremate.ai.service;

import com.procuremate.ai.AiScene;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.domain.AiCallLogRepository;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AI 闸门（docs/04 4.8 / 4.9，T2.5）。
 *
 * <p>所有"不让这次调用发生"的判断都收在这里，调用方只写 {@code gate.enter(...)}：
 * 开关 → 场景 → 输入长度 → 日限额 → 并发 → 熔断。顺序即优先级：先便宜的判断，
 * 后查库的判断，最后才是会阻塞的并发位。
 *
 * <p>并发位用 {@code try/finally} 释放，且按 {@code userId} 隔离——**绝不**用全局计数，
 * 否则一个人开满两个会话，别人永远 90010。
 *
 * <p>熔断是**内存态**、单实例语义。多实例部署时每个实例各自熔断，这是可接受的：
 * 熔断的目的是"别再打坏下游"，不是精确配额。要做全局熔断得先有 Redis，属于 B9 之外。
 */
@Slf4j
@Component
public class AiGate {

    /** 单用户当前在途的流式会话数。 */
    private final Map<Long, AtomicInteger> inFlight = new ConcurrentHashMap<>();

    /** 连续失败计数（熔断用）。 */
    private final AtomicInteger consecutiveFailures = new AtomicInteger();

    /** 熔断打开到何时（毫秒时间戳；0 表示未熔断）。 */
    private final AtomicLong circuitOpenUntil = new AtomicLong();

    private final AiProperties properties;
    private final AiCallLogRepository callLogRepository;

    public AiGate(@Qualifier("aiProperties") AiProperties properties,
                  AiCallLogRepository callLogRepository) {
        this.properties = properties;
        this.callLogRepository = callLogRepository;
    }

    /**
     * 进入一次 AI 调用。返回的 {@link Lease} 必须 {@code close()}——
     * 忘了关就让该用户永久少一个并发名额，比限流本身更糟。
     */
    public Lease enter(Long userId, AiScene scene, String message) {
        ensureEnabled();
        ensureScene(scene);
        ensureInputLength(message);
        ensureDailyLimit();
        ensureCircuitClosed();
        acquireConcurrency(userId);
        return new Lease(userId);
    }

    /** 总开关：关掉后所有 AI 端点返回 90006（HTTP 200，见 ErrorCode 约定）。 */
    public void ensureEnabled() {
        if (!properties.getFeature().isEnabled()) {
            throw new BizException(ErrorCode.AI_DISABLED);
        }
    }

    /** 场景白名单：未注册场景 90009；已注册但被配置关闭也是 90006。 */
    public void ensureScene(AiScene scene) {
        if (scene == null) {
            throw new BizException(ErrorCode.AI_SCENE_UNSUPPORTED);
        }
        if (!properties.getFeature().sceneEnabled(scene)) {
            throw new BizException(ErrorCode.AI_DISABLED);
        }
    }

    /** 输入长度：docs/04 4.8 给的是 2000 字符。 */
    public void ensureInputLength(String message) {
        if (message == null || message.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "message 不能为空");
        }
        int max = properties.getLimits().getMaxInputChars();
        if (message.length() > max) {
            throw new BizException(ErrorCode.AI_INPUT_TOO_LONG, "输入超过 " + max + " 字符");
        }
    }

    /**
     * 日限额：查 {@code as_ai_call_log} 今天的行数（失败也占额度）。
     * 0 表示不限，方便本地开发。
     */
    public void ensureDailyLimit() {
        int limit = properties.getLimits().getDailyCalls();
        if (limit <= 0) {
            return;
        }
        long used = callLogRepository.countSince(LocalDateTime.now().toLocalDate().atStartOfDay());
        if (used >= limit) {
            throw new BizException(ErrorCode.AI_DAILY_LIMIT, "今日 AI 调用已达上限 " + limit);
        }
    }

    /** 熔断打开期间直接 90001，不打模型。 */
    public void ensureCircuitClosed() {
        long until = circuitOpenUntil.get();
        if (until > System.currentTimeMillis()) {
            throw new BizException(ErrorCode.AI_UNAVAILABLE,
                    "模型服务熔断中，请 " + Math.max(1, (until - System.currentTimeMillis()) / 1000) + " 秒后重试");
        }
    }

    private void acquireConcurrency(Long userId) {
        int limit = properties.getLimits().getMaxConcurrentPerUser();
        if (limit <= 0 || userId == null) {
            return;
        }
        AtomicInteger counter = inFlight.computeIfAbsent(userId, key -> new AtomicInteger());
        int now = counter.incrementAndGet();
        if (now > limit) {
            counter.decrementAndGet();
            throw new BizException(ErrorCode.AI_CONCURRENT_LIMIT, "并发会话超过 " + limit + " 个");
        }
    }

    private void release(Long userId) {
        if (userId == null) {
            return;
        }
        inFlight.computeIfPresent(userId, (key, counter) ->
                counter.decrementAndGet() <= 0 ? null : counter);
    }

    /**
     * 记录一次失败：连续失败到阈值就打开熔断。
     * 成功时调用 {@link #onSuccess()} 清零计数。
     */
    public void onFailure() {
        int failures = consecutiveFailures.incrementAndGet();
        int threshold = properties.getLimits().getCircuitBreakFailures();
        if (threshold > 0 && failures >= threshold) {
            int seconds = properties.getLimits().getCircuitBreakOpenSeconds();
            circuitOpenUntil.set(System.currentTimeMillis() + seconds * 1000L);
            consecutiveFailures.set(0);
            log.warn("AI 熔断打开 {} 秒（连续失败 {} 次）", seconds, failures);
        }
    }

    public void onSuccess() {
        consecutiveFailures.set(0);
    }

    /** 当前是否熔断中（测试与健康检查用）。 */
    public boolean isCircuitOpen() {
        return circuitOpenUntil.get() > System.currentTimeMillis();
    }

    /** 并发名额租约。 */
    public final class Lease implements AutoCloseable {

        private final Long userId;
        private boolean closed;

        private Lease(Long userId) {
            this.userId = userId;
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                release(userId);
            }
        }
    }
}
