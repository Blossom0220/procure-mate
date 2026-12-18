package com.procuremate.ai.service;

import com.procuremate.ai.AiScene;
import com.procuremate.ai.api.dto.ChatRequest;
import com.procuremate.ai.api.dto.ConversationDetail;
import com.procuremate.ai.api.dto.ConversationView;
import com.procuremate.ai.api.dto.MessageView;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.config.PromptLoader;
import com.procuremate.ai.config.TokenMeterAdvisor;
import com.procuremate.ai.domain.AiCallLog;
import com.procuremate.ai.domain.AiConversation;
import com.procuremate.ai.domain.AiConversationRepository;
import com.procuremate.ai.domain.AiMessage;
import com.procuremate.ai.domain.AiMessageRepository;
import com.procuremate.ai.tool.ErpTools;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.common.web.TraceIdFilter;
import com.procuremate.kb.api.dto.KbSearchRequest;
import com.procuremate.kb.api.dto.KbSearchResponse;
import com.procuremate.kb.service.KbService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 对话编排（docs/05 5.5，T2.3）。
 *
 * <p>一次请求的生命周期：鉴权 → 闸门 → 会话归属 → 落 user 消息 → 组装 Prompt 流式取
 * delta/tool → 落 assistant 消息 + 调用日志 → done。任何异常都必须**变成 error 事件**
 * 而不是 500——SSE 一旦开流，HTTP 状态就锁死在 200 了（docs/03 3.11）。
 *
 * <p>工具子集按场景挂：{@code GENERAL} 挂全部只读工具；{@code PR_DRAFT} 不挂工具
 * （草稿阶段给它查库存属于越权，docs/04 4.5）。
 *
 * <p>会话记忆：每条消息都由这里落 {@code as_message}，{@link ChatMemory} 只回放
 * {@code as_message} 里的 user/assistant 行（见 {@code JdbcChatMemoryRepository}），
 * 两边共用一张表，不重复存。
 */
@Slf4j
@Service
public class AiChatService {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 允许挂全部只读工具的场景。 */
    private static final java.util.Set<AiScene> TOOL_SCENES = java.util.EnumSet.of(AiScene.GENERAL);

    private final ChatClient chatClient;
    private final ChatMemory chatMemory;
    private final AiGate gate;
    private final PromptLoader promptLoader;
    private final TokenMeterAdvisor meter;
    private final ErpTools erpTools;
    private final AiConversationRepository conversationRepository;
    private final AiMessageRepository messageRepository;
    private final AiProperties properties;
    private final KbService kbService;
    private final ObjectMapper objectMapper;

    public AiChatService(@Qualifier("chatClient") ChatClient chatClient,
                         ChatMemory chatMemory,
                         AiGate gate,
                         PromptLoader promptLoader,
                         TokenMeterAdvisor meter,
                         ErpTools erpTools,
                         AiConversationRepository conversationRepository,
                         AiMessageRepository messageRepository,
                         @Qualifier("aiProperties") AiProperties properties,
                         KbService kbService,
                         ObjectMapper objectMapper) {
        this.chatClient = chatClient;
        this.chatMemory = chatMemory;
        this.gate = gate;
        this.promptLoader = promptLoader;
        this.meter = meter;
        this.erpTools = erpTools;
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.properties = properties;
        this.kbService = kbService;
        this.objectMapper = objectMapper;
    }

    /** 会话列表：只回当前用户自己的会话。 */
    @Transactional(readOnly = true)
    public List<ConversationView> conversations(Long userId) {
        return conversationRepository.findByUserIdOrderByUpdatedAtDesc(userId).stream()
                .map(this::toView)
                .toList();
    }

    /** 会话详情：归属不符一律 10003，不做"存在但无权"的区分。 */
    @Transactional(readOnly = true)
    public ConversationDetail conversation(Long userId, Long conversationId) {
        AiConversation conversation = conversationRepository.findByIdAndUserId(conversationId, userId)
                .orElseThrow(() -> new BizException(ErrorCode.FORBIDDEN, "会话不存在或不属于当前用户"));
        List<MessageView> messages = messageRepository
                .findByConversationIdOrderByCreatedAtAscIdAsc(conversationId).stream()
                .filter(m -> "user".equals(m.getRole()) || "assistant".equals(m.getRole()))
                .map(m -> new MessageView(m.getId(), m.getRole(), m.getContent(),
                        m.getToolCalls(), m.getCitations(),
                        m.getCreatedAt() == null ? null : m.getCreatedAt().format(TIME_FMT)))
                .toList();
        return new ConversationDetail(toView(conversation), messages);
    }

    /** 删除会话：级联删消息（V1 外键 on delete cascade）。 */
    @Transactional
    public void deleteConversation(Long userId, Long conversationId) {
        AiConversation conversation = conversationRepository.findByIdAndUserId(conversationId, userId)
                .orElseThrow(() -> new BizException(ErrorCode.FORBIDDEN, "会话不存在或不属于当前用户"));
        messageRepository.deleteByConversationId(conversationId);
        conversationRepository.delete(conversation);
        chatMemory.clear(String.valueOf(conversationId));
    }

    /**
     * 一轮对话，返回 {@link SseEmitter}。控制器只负责把它交给 MVC，不碰业务。
     *
     * <p>为什么要异步：模型流式返回可能持续数十秒，占着 Tomcat 工作线程会让整个应用
     * 的并发数塌方。闸门在这里已经拿到了并发位，若开异步失败必须归还。
     */
    public SseEmitter chat(Long userId, ChatRequest request) {
        AiScene scene = AiScene.of(request.scene());
        long startedAt = System.currentTimeMillis();
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        // 未知场景时 scene 为 null：这里不能直接取 name()，否则 NPE 会绕过闸门变成 500。
        // 记原始入参便于排查，真正的 90009 由 gate.ensureScene 抛出。
        String sceneCode = scene == null ? String.valueOf(request.scene()) : scene.name();
        AiCallLog logRow = meter.newLog(traceId, sceneCode, properties.getModelName());

        SseEmitter emitter = new SseEmitter(Duration.ofMillis(properties.getLimits().getTimeoutMs()).toMillis());
        AtomicBoolean finished = new AtomicBoolean(false);
        AiGate.Lease lease;

        // 会话归属校验放在闸门之后：先挡明显不合法（关着/超长），再查库。
        AiConversation conversation;
        try {
            lease = gate.enter(userId, scene, request.message());
        } catch (BizException e) {
            failStream(emitter, finished, logRow, e.getErrorCode(), e.getMessage(), startedAt, null);
            return emitter;
        }
        try {
            conversation = resolveConversation(userId, request.conversationId(), scene);
            saveUserMessage(conversation, request.message());
            send(emitter, "meta", Map.of(
                    "conversationId", conversation.getId(),
                    "traceId", traceId == null ? "" : traceId));
        } catch (BizException e) {
            lease.close();
            meter.recordFailure(logRow, e.getErrorCode().code(), System.currentTimeMillis() - startedAt);
            sendError(emitter, e.getErrorCode().code(), e.getMessage());
            emitter.complete();
            return emitter;
        } catch (RuntimeException e) {
            lease.close();
            meter.recordFailure(logRow, ErrorCode.AI_UNAVAILABLE.code(), System.currentTimeMillis() - startedAt);
            log.warn("AI 开流前失败: {}", e.toString());
            sendError(emitter, ErrorCode.AI_UNAVAILABLE.code(), "AI 服务暂不可用");
            emitter.complete();
            return emitter;
        }

        String systemPrompt = promptLoader.get(scene);
        List<KbSearchResponse.Hit> ragHits = null;

        // RAG 分支（docs/05 5.5，scene=KB_QA）：检索 → 命中则拼 <context> 并回显 citation；
        // 无命中或全部低于阈值 → 固定话术，**跳过模型调用**（docs/04 S-6「兜底」）。
        if (scene == AiScene.KB_QA) {
            try {
                ragHits = kbService.search(new KbSearchRequest(request.message(), null, null)).hits();
            } catch (BizException e) {
                lease.close();
                meter.recordFailure(logRow, e.getErrorCode().code(), System.currentTimeMillis() - startedAt);
                sendError(emitter, e.getErrorCode().code(), "检索服务暂不可用");
                emitter.complete();
                return emitter;
            } catch (RuntimeException e) {
                lease.close();
                meter.recordFailure(logRow, ErrorCode.AI_UNAVAILABLE.code(), System.currentTimeMillis() - startedAt);
                log.warn("KB 检索失败: {}", e.toString());
                sendError(emitter, ErrorCode.AI_UNAVAILABLE.code(), "检索服务暂不可用");
                emitter.complete();
                return emitter;
            }

            if (ragHits.isEmpty()) {
                // 不进 LLM：只发固定话术，仍按"成功的一轮"落 assistant 消息（citations=[]）并写 done。
                gate.onSuccess();
                String answer = KbQaSupport.NO_EVIDENCE;
                try {
                    send(emitter, "delta", Map.of("text", answer));
                } catch (RuntimeException e) {
                    failStream(emitter, finished, logRow, ErrorCode.AI_UNAVAILABLE,
                            ErrorCode.AI_UNAVAILABLE.message(), startedAt, lease);
                    return emitter;
                }
                finish(emitter, finished, conversation, logRow, answer, true, null, startedAt, lease, ragHits);
                return emitter;
            }

            for (int i = 0; i < ragHits.size(); i++) {
                try {
                    send(emitter, "citation", KbQaSupport.citation(i + 1, ragHits.get(i)));
                } catch (RuntimeException e) {
                    failStream(emitter, finished, logRow, ErrorCode.AI_UNAVAILABLE,
                            ErrorCode.AI_UNAVAILABLE.message(), startedAt, lease);
                    return emitter;
                }
            }
            systemPrompt = KbQaSupport.systemWithContext(systemPrompt, ragHits, KbQaSupport.MAX_HIT_CHARS);
        }

        ChatClient.ChatClientRequestSpec spec = chatClient.prompt()
                .system(systemPrompt)
                .user(request.message())
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, String.valueOf(conversation.getId())))
                .advisors(a -> a.param(TokenMeterAdvisor.CTX_LOG, logRow));

        // 工具子集：只有 GENERAL 场景挂全部只读工具（docs/04 4.5）。
        if (TOOL_SCENES.contains(scene)) {
            spec = spec.tools(erpTools);
        }

        pump(emitter, finished, conversation, logRow, spec, lease, startedAt, ragHits);
        return emitter;
    }

    /**
     * 把模型的流"泵"到 {@link SseEmitter}。
     *
     * <p>三个关键点：
     * <ol>
     *   <li>{@code publishOn(boundedElastic)}：模型 SDK 的流在 netty/reactor-http 线程上跑，
     *       把 {@code emitter.send} 挪到弹性线程池，避免慢客户端拖住 IO 线程。</li>
     *   <li>{@code onErrorResume}：Reactor 的错误必须在这里接住并转成 SSE 的 {@code error}
     *       事件。只挂 {@code doOnError} 会让错误继续向下传播，末端再抛 {@code ErrorCallback}
     *       或直接把连接掐断——实测表现就是"只收到 meta 就断流"。</li>
     *   <li>{@code subscribe()} 而非 {@code blockLast()}：入口线程立刻返回，SSE 才能先 flush
     *       出 meta，后续 delta 才不会攒在缓冲区里等超时。</li>
     * </ol>
     */
    private void pump(SseEmitter emitter, AtomicBoolean finished, AiConversation conversation,
                      AiCallLog logRow, ChatClient.ChatClientRequestSpec spec,
                      AiGate.Lease lease, long startedAt, List<KbSearchResponse.Hit> ragHits) {
        StringBuilder answer = new StringBuilder();
        spec.stream().chatClientResponse()
                .timeout(Duration.ofMillis(properties.getLimits().getTimeoutMs()))
                .publishOn(Schedulers.boundedElastic())
                .doOnNext(response -> {
                    String delta = deltaOf(response);
                    if (delta.isEmpty() || finished.get()) {
                        return;
                    }
                    answer.append(delta);
                    // 输出护栏：中英混排按 1 token ≈ 2 字符保守折算（docs/04 4.8）。
                    if (answer.length() > properties.getLimits().getMaxOutputChars()) {
                        throw new BizException(ErrorCode.AI_BLOCKED, "输出过长已截断");
                    }
                    send(emitter, "delta", Map.of("text", delta));
                })
                .doOnComplete(() -> {
                    gate.onSuccess();
                    finish(emitter, finished, conversation, logRow, answer.toString(), true, null, startedAt, lease, ragHits);
                })
                .onErrorResume(error -> {
                    finish(emitter, finished, conversation, logRow, answer.toString(), false, error, startedAt, lease, ragHits);
                    return Flux.empty();
                })
                .subscribe();
    }

    private AiConversation resolveConversation(Long userId, Long conversationId, AiScene scene) {
        if (conversationId == null) {
            AiConversation created = new AiConversation();
            created.setUserId(userId == null ? 0L : userId);
            created.setScene(scene.name());
            return conversationRepository.save(created);
        }
        return conversationRepository.findByIdAndUserId(conversationId, userId)
                .orElseThrow(() -> new BizException(ErrorCode.FORBIDDEN, "会话不存在或不属于当前用户"));
    }

    private void saveUserMessage(AiConversation conversation, String message) {
        AiMessage row = new AiMessage();
        row.setConversationId(conversation.getId());
        row.setRole("user");
        row.setContent(message);
        messageRepository.save(row);
        // 首轮消息兼作标题：截 30 字，不额外问模型。
        if (conversation.getTitle() == null || conversation.getTitle().isBlank()) {
            conversation.setTitle(message.length() > 30 ? message.substring(0, 30) : message);
            conversationRepository.save(conversation);
        }
    }

    /**
     * 收尾（成功/失败共用入口，靠 {@code finished} 保证只跑一次）。
     *
     * <p>失败路径直接转 {@link #failStream}；闸门自己的拒绝不走这里——
     * 只有"模型真的失败"才该累加熔断计数。
     */
    private void finish(SseEmitter emitter, AtomicBoolean finished, AiConversation conversation,
                        AiCallLog logRow, String answer, boolean success, Throwable error,
                        long startedAt, AiGate.Lease lease, List<KbSearchResponse.Hit> ragHits) {
        if (!success) {
            ErrorCode code = error instanceof BizException biz ? biz.getErrorCode() : ErrorCode.AI_UNAVAILABLE;
            log.warn("AI 流式失败: code={}, err={}", code.code(), error == null ? "" : error.toString());
            gate.onFailure();
            failStream(emitter, finished, logRow, code, code.message(), startedAt, lease);
            return;
        }
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        long latency = System.currentTimeMillis() - startedAt;
        try {
            saveAssistantMessage(conversation, answer, logRow, ragHits);
            send(emitter, "done", Map.of(
                    "tokenIn", logRow.getTokenIn() == null ? 0 : logRow.getTokenIn(),
                    "tokenOut", logRow.getTokenOut() == null ? 0 : logRow.getTokenOut(),
                    "latencyMs", latency));
            logRow.setLatencyMs((int) latency);
            meter.save(logRow);
        } catch (RuntimeException e) {
            log.warn("AI 收尾失败: {}", e.toString());
            meter.recordFailure(logRow, ErrorCode.AI_UNAVAILABLE.code(), latency);
        } finally {
            if (lease != null) {
                lease.close();
            }
            emitter.complete();
        }
    }

    /**
     * 失败收尾：写元数据、发 error 事件、结束流。
     *
     * <p>{@code gate.onFailure()} 由 {@link #finish} 的失败分支调用——闸门自身的拒绝
     * （90006/90008/90010/90011/熔断）不该累加"连续失败"，否则一次限流就能把熔断打开。
     */
    private void failStream(SseEmitter emitter, AtomicBoolean finished, AiCallLog logRow,
                            ErrorCode code, String message, long startedAt, AiGate.Lease lease) {
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        try {
            meter.recordFailure(logRow, code.code(), System.currentTimeMillis() - startedAt);
            sendError(emitter, code.code(), message);
        } finally {
            if (lease != null) {
                lease.close();
            }
            emitter.complete();
        }
    }

    private void saveAssistantMessage(AiConversation conversation, String answer, AiCallLog logRow,
                                      List<KbSearchResponse.Hit> ragHits) {
        try {
            AiMessage row = new AiMessage();
            row.setConversationId(conversation.getId());
            row.setRole("assistant");
            row.setContent(answer);
            // 只有 KB_QA 分支才写 citations：非 RAG 场景保持 NULL，不伪造空数组
            if (ragHits != null) {
                try {
                    row.setCitations(objectMapper.writeValueAsString(KbQaSupport.citations(ragHits)));
                } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                    log.warn("citations 序列化失败: {}", e.toString());
                    row.setCitations("[]");
                }
            }
            row.setTokenIn(logRow.getTokenIn());
            row.setTokenOut(logRow.getTokenOut());
            messageRepository.save(row);
        } catch (RuntimeException e) {
            log.warn("落 assistant 消息失败: {}", e.toString());
        }
    }

    private String deltaOf(org.springframework.ai.chat.client.ChatClientResponse response) {
        if (response == null || response.chatResponse() == null) {
            return "";
        }
        ChatResponse chatResponse = response.chatResponse();
        if (chatResponse.getResult() == null || chatResponse.getResult().getOutput() == null) {
            return "";
        }
        String text = chatResponse.getResult().getOutput().getText();
        return text == null ? "" : text;
    }

    private void send(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            log.debug("SSE 发送失败（客户端已断开）: event={}", event);
            throw new BizException(ErrorCode.AI_UNAVAILABLE, "连接已断开");
        }
    }

    private void sendError(SseEmitter emitter, String code, String message) {
        try {
            emitter.send(SseEmitter.event().name("error")
                    .data(Map.of("code", code, "message", message == null ? "" : message),
                            MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            log.debug("SSE error 事件发送失败（客户端已断开）");
        }
    }

    private ConversationView toView(AiConversation conversation) {
        return new ConversationView(conversation.getId(), conversation.getScene(),
                conversation.getTitle(),
                conversation.getUpdatedAt() == null ? null
                        : conversation.getUpdatedAt().format(TIME_FMT));
    }

    /** 让 IDE 与测试都能看到"哪些场景带工具"，避免两处各写一份白名单。 */
    public boolean sceneHasTools(AiScene scene) {
        return TOOL_SCENES.contains(scene);
    }
}
