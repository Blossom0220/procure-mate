package com.procuremate.ai.domain;

import com.procuremate.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * AI 调用审计（{@code as_ai_call_log}，V1 建表 + V6 补 cost/tool_chain/is_success/error_code）。
 *
 * <p>失败调用**也要落**：错误码分布是排查"AI 为什么不好用"的第一手数据（docs/04 4.10）。
 * {@code cost} 是按 {@code ai.pricing} 折算的估算值，不是账单。
 */
@Getter
@Setter
@Entity
@Table(name = "as_ai_call_log")
public class AiCallLog extends BaseEntity {

    @Column(name = "trace_id", nullable = false, length = 32)
    private String traceId;

    @Column(name = "scene", nullable = false, length = 32)
    private String scene;

    @Column(name = "model", nullable = false, length = 64)
    private String model;

    @Column(name = "token_in", nullable = false)
    private Integer tokenIn = 0;

    @Column(name = "token_out", nullable = false)
    private Integer tokenOut = 0;

    @Column(name = "cost", nullable = false, precision = 12, scale = 6)
    private BigDecimal cost = BigDecimal.ZERO;

    @Column(name = "latency_ms", nullable = false)
    private Integer latencyMs = 0;

    @Column(name = "tool_chain", columnDefinition = "json")
    private String toolChain;

    @Column(name = "is_success", nullable = false)
    private Boolean isSuccess = Boolean.TRUE;

    @Column(name = "error_code", length = 16)
    private String errorCode;
}
