package com.procuremate.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.procuremate.ai.AiScene;
import com.procuremate.ai.api.dto.ChatRequest;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.config.PromptLoader;
import com.procuremate.ai.config.TokenMeterAdvisor;
import com.procuremate.ai.domain.AiCallLog;
import com.procuremate.ai.domain.AiCallLogRepository;
import com.procuremate.ai.domain.AiConversation;
import com.procuremate.ai.domain.AiConversationRepository;
import com.procuremate.ai.domain.AiMessage;
import com.procuremate.ai.domain.AiMessageRepository;
import com.procuremate.ai.tool.ErpTools;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.kb.api.dto.KbSearchRequest;
import com.procuremate.kb.api.dto.KbSearchResponse;
import com.procuremate.kb.service.KbService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code KB_QA} RAG 编排单测（B14，docs/05 5.5）。
 *
 * <p>覆盖三条承诺：
 * <ol>
 *   <li>无命中：不回模型、返回固定话术、assistant 消息 {@code citations=[]}；</li>
 *   <li>有命中：{@code <context>} 注入 system、assistant 消息带编号引用；</li>
 *   <li>检索失败：发 error 事件、不产生 assistant 消息、不调模型。</li>
 * </ol>
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class AiChatServiceRagTest {

    @Mock
    private ChatClient chatClient;
    @Mock
    private ChatClient.ChatClientRequestSpec requestSpec;
    @Mock
    private ChatClient.StreamResponseSpec streamSpec;
    @Mock
    private ChatMemory chatMemory;
    @Mock
    private PromptLoader promptLoader;
    @Mock
    private TokenMeterAdvisor meter;
    @Mock
    private ErpTools erpTools;
    @Mock
    private AiConversationRepository conversationRepository;
    @Mock
    private AiMessageRepository messageRepository;
    @Mock
    private AiCallLogRepository callLogRepository;
    @Mock
    private KbService kbService;

    private AiProperties properties;
    private AiChatService service;

    @BeforeEach
    void setUp() {
        properties = new AiProperties();
        AiGate gate = new AiGate(properties, callLogRepository);
        when(callLogRepository.countSince(any())).thenReturn(0L);
        service = new AiChatService(chatClient, chatMemory, gate, promptLoader, meter, erpTools,
                conversationRepository, messageRepository, properties, kbService, new ObjectMapper());

        when(promptLoader.get(any())).thenReturn("问答模板");
        when(meter.newLog(any(), anyString(), anyString())).thenReturn(new AiCallLog());
        when(conversationRepository.save(any())).thenAnswer(inv -> {
            AiConversation conversation = inv.getArgument(0);
            if (conversation.getId() == null) {
                conversation.setId(7L);
            }
            return conversation;
        });
        when(messageRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void kbQaWithoutHitsSkipsModelAndReturnsNoEvidence() {
        when(kbService.search(any())).thenReturn(new KbSearchResponse(List.of(), 1));

        service.chat(1L, new ChatRequest(null, "质量异议期是多久", AiScene.KB_QA.name(), null));

        verify(kbService).search(any(KbSearchRequest.class));
        verify(chatClient, never()).prompt();
        ArgumentCaptor<AiMessage> captor = ArgumentCaptor.forClass(AiMessage.class);
        verify(messageRepository, times(2)).save(captor.capture());
        AiMessage assistant = captor.getAllValues().get(1);
        assertThat(assistant.getRole()).isEqualTo("assistant");
        assertThat(assistant.getContent()).isEqualTo(KbQaSupport.NO_EVIDENCE);
        assertThat(assistant.getCitations()).isEqualTo("[]");
        verify(meter).save(any());
    }

    @Test
    void kbQaWithHitsInjectsContextAndStoresCitations() {
        List<KbSearchResponse.Hit> hits = List.of(
                new KbSearchResponse.Hit(11L, 5L, "质量异议期制度", 3, 0.93,
                        "验收后 7 日内提出", "contract", null));
        when(kbService.search(any())).thenReturn(new KbSearchResponse(hits, 2));
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.advisors(any(Consumer.class))).thenReturn(requestSpec);
        when(requestSpec.stream()).thenReturn(streamSpec);
        when(streamSpec.chatClientResponse()).thenReturn(Flux.empty());

        service.chat(1L, new ChatRequest(null, "质量异议期是多久", AiScene.KB_QA.name(), null));

        ArgumentCaptor<String> systemCaptor = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(systemCaptor.capture());
        assertThat(systemCaptor.getValue())
                .startsWith("问答模板\n\n<context>")
                .contains("[1] 《质量异议期制度》 第3页")
                .contains("验收后 7 日内提出");
        ArgumentCaptor<AiMessage> captor = ArgumentCaptor.forClass(AiMessage.class);
        // pump 走 publishOn(boundedElastic)，完成信号在弹性线程上，必须等待
        verify(messageRepository, timeout(2000).times(2)).save(captor.capture());
        AiMessage assistant = captor.getAllValues().get(1);
        assertThat(assistant.getCitations())
                .contains("\"index\":1")
                .contains("\"title\":\"质量异议期制度\"")
                .contains("\"pageNo\":3")
                .contains("\"chunkId\":11")
                .contains("\"documentId\":5");
        verify(meter, timeout(2000)).save(any());
    }

    @Test
    void kbQaSearchFailureSendsErrorAndSkipsModel() {
        when(kbService.search(any()))
                .thenThrow(new BizException(ErrorCode.INDEX_FAILED, "向量化服务未启用"));

        service.chat(1L, new ChatRequest(null, "质量异议期是多久", AiScene.KB_QA.name(), null));

        verify(chatClient, never()).prompt();
        // 只落了 user 消息，没有 assistant 消息
        ArgumentCaptor<AiMessage> captor = ArgumentCaptor.forClass(AiMessage.class);
        verify(messageRepository, times(1)).save(captor.capture());
        assertThat(captor.getValue().getRole()).isEqualTo("user");
        verify(meter).recordFailure(any(), eq(ErrorCode.INDEX_FAILED.code()), anyLong());
        verify(meter, never()).save(any());
    }

    @Test
    void generalSceneDoesNotTouchKbAndKeepsCitationsNull() {
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.advisors(any(Consumer.class))).thenReturn(requestSpec);
        when(requestSpec.tools(any(Object[].class))).thenReturn(requestSpec);
        when(requestSpec.stream()).thenReturn(streamSpec);
        when(streamSpec.chatClientResponse()).thenReturn(Flux.empty());

        service.chat(1L, new ChatRequest(null, "库存有多少", AiScene.GENERAL.name(), null));

        verify(kbService, never()).search(any());
        ArgumentCaptor<String> systemCaptor = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(systemCaptor.capture());
        assertThat(systemCaptor.getValue()).isEqualTo("问答模板");
        ArgumentCaptor<AiMessage> captor = ArgumentCaptor.forClass(AiMessage.class);
        verify(messageRepository, timeout(2000).times(2)).save(captor.capture());
        assertThat(captor.getAllValues().get(1).getCitations()).isNull();
        verify(requestSpec).tools(any(Object[].class));
        verify(meter, timeout(2000)).save(any());
    }
}
