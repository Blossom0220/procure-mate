package com.procuremate.ai.config;

import com.procuremate.ai.domain.AiCallLog;
import com.procuremate.ai.domain.AiCallLogRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;

/**
 * 计量 + 审计 Advisor（docs/04 4.10，T2.4）。
 *
 * <p>每轮对话写一条 {@code as_ai_call_log}：成功失败都写，失败带 error_code。
 * 它**只是观察者**：写日志失败必须吞掉，绝不能因为审计挂了让用户的话聊不下去。
 *
 * <p>为什么用 Advisor 而不是在 Service 里手写：token 只有在模型返回后才拿得到，
 * Advisor 是唯一"看得到 ChatResponse 且不打断流"的位置。
 *
 * <p>计量在成功路径上不消耗流：{@code adviseStream} 用 {@code doOnNext} 旁路观测。
 * 失败路径由调用方 {@link #recordFailure} 补记——流错误在 Reactor 里不经过
 * Advisor 的 {@code doOnNext}，硬塞会丢错误码。
 */
@Slf4j
@Component
public class TokenMeterAdvisor implements CallAdvisor, StreamAdvisor {

    /** 调用记录在 context 里的键：调用方先 set，本 Advisor 读完落库。 */
    public static final String CTX_LOG = "ai.callLog";

    private final AiCallLogRepository repository;
    private final AiProperties properties;

    public TokenMeterAdvisor(AiCallLogRepository repository,
                             @Qualifier("aiProperties") AiProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    @Override
    public String getName() {
        return "TokenMeterAdvisor";
    }

    @Override
    public int getOrder() {
        // 计量在日志之后、护栏之前（docs/04 4.2 固定顺序：记忆 → 日志 → 计量 → 护栏）。
        return 20;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        ChatClientResponse response = chain.nextCall(request);
        meter(request, response);
        return response;
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return chain.nextStream(request).doOnNext(response -> meter(request, response));
    }

    private void meter(ChatClientRequest request, ChatClientResponse response) {
        AiCallLog draft = contextLog(request);
        if (draft == null) {
            return;
        }
        ChatResponse chatResponse = response == null ? null : response.chatResponse();
        Usage usage = usageOf(chatResponse);
        if (usage != null) {
            Integer in = usage.getPromptTokens();
            Integer out = usage.getCompletionTokens();
            draft.setTokenIn(in == null ? 0 : in);
            draft.setTokenOut(out == null ? 0 : out);
            draft.setCost(estimate(in == null ? 0 : in, out == null ? 0 : out));
        }
        saveQuietly(draft);
    }

    /**
     * 失败补记（docs/04 4.9）。调用方 catch 到异常后调用，
     * {@code latencyMs} 传真实耗时，便于按场景看"超时型失败"占比。
     */
    public void recordFailure(AiCallLog draft, String errorCode, long latencyMs) {
        if (draft == null) {
            return;
        }
        draft.setIsSuccess(false);
        draft.setErrorCode(errorCode);
        draft.setLatencyMs((int) Math.min(Integer.MAX_VALUE, latencyMs));
        saveQuietly(draft);
    }

    private AiCallLog contextLog(ChatClientRequest request) {
        Object value = request == null || request.context() == null
                ? null : request.context().get(CTX_LOG);
        return value instanceof AiCallLog log ? log : null;
    }

    private Usage usageOf(ChatResponse response) {
        if (response == null || response.getMetadata() == null) {
            return null;
        }
        return response.getMetadata().getUsage();
    }

    private BigDecimal estimate(int in, int out) {
        double input = in / 1000.0 * properties.getPricing().getInputPer1k();
        double output = out / 1000.0 * properties.getPricing().getOutputPer1k();
        return BigDecimal.valueOf(input + output).setScale(6, RoundingMode.HALF_UP);
    }

    /** 成功落库入口：调用方补齐 latency/scene/model 后调用（与 recordFailure 对称）。 */
    public void save(AiCallLog draft) {
        saveQuietly(draft);
    }

    private void saveQuietly(AiCallLog draft) {
        try {
            if (draft.getLatencyMs() == null || draft.getLatencyMs() == 0) {
                draft.setLatencyMs(0);
            }
            repository.save(draft);
        } catch (RuntimeException e) {
            log.warn("写 AI 调用日志失败（不影响对话）: traceId={}, err={}",
                    draft.getTraceId(), e.toString());
        }
    }

    /** 新建一条待落库的日志草稿，由调用方填 traceId/scene/model。 */
    public AiCallLog newLog(String traceId, String scene, String model) {
        AiCallLog logRow = new AiCallLog();
        logRow.setTraceId(traceId == null ? "unknown" : traceId);
        logRow.setScene(scene);
        logRow.setModel(model == null ? "unknown" : model);
        logRow.setLatencyMs(0);
        logRow.setIsSuccess(true);
        logRow.setCost(BigDecimal.ZERO);
        return logRow;
    }

    /** 供限流/熔断查询：今天 0 点起。 */
    public LocalDateTime startOfToday() {
        return LocalDateTime.now().toLocalDate().atStartOfDay();
    }
}
