package com.procuremate.ai.service;

import com.procuremate.ai.AiScene;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.domain.AiCallLogRepository;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T2.5 AI 闸门单测：开关 / 场景 / 长度 / 日限 / 熔断 / 并发租约。
 *
 * <p>闸门是"最贵的调用之前唯一一道防线"，它的每个分支都对应一个错误码，
 * 所以这里逐个错误码断言，避免以后改限制时静默漂移。
 */
@Tag("unit")
class AiGateTest {

    private AiProperties properties;
    private AiCallLogRepository callLogRepository;
    private AiGate gate;

    @BeforeEach
    void setUp() {
        properties = new AiProperties();
        callLogRepository = mock(AiCallLogRepository.class);
        when(callLogRepository.countSince(any())).thenReturn(0L);
        gate = new AiGate(properties, callLogRepository);
    }

    @Test
    void enterPassesWhenEverythingDefault() {
        AiGate.Lease lease = gate.enter(1L, AiScene.GENERAL, "查一下 0402 电容库存");

        assertThat(lease).isNotNull();
        lease.close();
    }

    @Test
    void disabledFeatureThrows90006() {
        properties.getFeature().setEnabled(false);

        assertCode(() -> gate.enter(1L, AiScene.GENERAL, "hi"), ErrorCode.AI_DISABLED);
    }

    @Test
    void unknownSceneThrows90009() {
        assertCode(() -> gate.enter(1L, null, "hi"), ErrorCode.AI_SCENE_UNSUPPORTED);
    }

    @Test
    void sceneSwitchedOffInConfigThrows90006() {
        properties.getFeature().getScenes().put(AiScene.KB_QA.name(), false);

        assertCode(() -> gate.enter(1L, AiScene.KB_QA, "hi"), ErrorCode.AI_DISABLED);
        // 其他场景不受影响
        gate.enter(1L, AiScene.GENERAL, "hi").close();
    }

    @Test
    void blankMessageThrows10001() {
        assertCode(() -> gate.enter(1L, AiScene.GENERAL, "   "), ErrorCode.PARAM_INVALID);
    }

    @Test
    void tooLongMessageThrows90008() {
        properties.getLimits().setMaxInputChars(10);

        assertCode(() -> gate.enter(1L, AiScene.GENERAL, "x".repeat(11)), ErrorCode.AI_INPUT_TOO_LONG);
        // 正好等于上限要放行
        gate.enter(1L, AiScene.GENERAL, "x".repeat(10)).close();
    }

    @Test
    void dailyLimitThrows90011() {
        properties.getLimits().setDailyCalls(3);
        when(callLogRepository.countSince(any())).thenReturn(3L);

        assertCode(() -> gate.enter(1L, AiScene.GENERAL, "hi"), ErrorCode.AI_DAILY_LIMIT);
    }

    @Test
    void dailyLimitZeroMeansUnlimited() {
        properties.getLimits().setDailyCalls(0);
        when(callLogRepository.countSince(any())).thenReturn(999_999L);

        gate.enter(1L, AiScene.GENERAL, "hi").close();
    }

    @Test
    void concurrencyLimitIsPerUserAndReleasedOnClose() {
        properties.getLimits().setMaxConcurrentPerUser(1);

        AiGate.Lease first = gate.enter(1L, AiScene.GENERAL, "hi");
        assertCode(() -> gate.enter(1L, AiScene.GENERAL, "hi"), ErrorCode.AI_CONCURRENT_LIMIT);
        // 另一个用户不受影响
        gate.enter(2L, AiScene.GENERAL, "hi").close();

        first.close();
        // 释放后同一用户可以再进
        gate.enter(1L, AiScene.GENERAL, "hi").close();
    }

    @Test
    void closeIsIdempotent() {
        properties.getLimits().setMaxConcurrentPerUser(1);

        AiGate.Lease lease = gate.enter(1L, AiScene.GENERAL, "hi");
        lease.close();
        lease.close();

        // 重复 close 不能把别人的名额减掉
        gate.enter(1L, AiScene.GENERAL, "hi").close();
        gate.enter(1L, AiScene.GENERAL, "hi").close();
    }

    @Test
    void failureThresholdOpensCircuitAndBlocksNextCall() {
        properties.getLimits().setCircuitBreakFailures(3);
        properties.getLimits().setCircuitBreakOpenSeconds(60);

        gate.onFailure();
        gate.onFailure();
        assertThat(gate.isCircuitOpen()).isFalse();

        gate.onFailure();
        assertThat(gate.isCircuitOpen()).isTrue();
        assertCode(() -> gate.enter(1L, AiScene.GENERAL, "hi"), ErrorCode.AI_UNAVAILABLE);
    }

    @Test
    void successResetsFailureCounter() {
        properties.getLimits().setCircuitBreakFailures(3);

        gate.onFailure();
        gate.onFailure();
        gate.onSuccess();
        gate.onFailure();
        gate.onFailure();

        assertThat(gate.isCircuitOpen()).isFalse();
    }

    @Test
    void zeroFailureThresholdDisablesCircuitBreaker() {
        properties.getLimits().setCircuitBreakFailures(0);

        for (int i = 0; i < 20; i++) {
            gate.onFailure();
        }

        assertThat(gate.isCircuitOpen()).isFalse();
    }

    private void assertCode(Runnable action, ErrorCode expected) {
        assertThatThrownBy(action::run)
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getErrorCode()).isEqualTo(expected));
    }
}
