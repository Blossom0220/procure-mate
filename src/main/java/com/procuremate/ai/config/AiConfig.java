package com.procuremate.ai.config;

import com.procuremate.ai.AiScene;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.SafeGuardAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * AI 基座装配（docs/04 4.2，T2.1）。
 *
 * <p>Advisor 顺序**固定**：记忆 → 日志 → 计量 → 护栏。顺序即结果，改动前先看
 * docs/04 4.2「Advisor 顺序固定」一段。
 *
 * <p>为什么计量 Advisor 不在这里挂：它要写 {@code as_ai_call_log}，依赖
 * {@code TokenMeterAdvisor}（B9 落地）。B7 先交付"能对话、能调工具"的骨架，
 * 计量在 B9 按场景补挂，避免 B7 依赖尚不存在的类。
 *
 * <p>模型不可用时应用仍要能启动（docs/06 6.5 硬性要求）：{@code ChatModel} 由
 * Spring AI 自动配置注入，无 Key 时 {@code OpenAiAutoConfiguration} 仍会建 Bean
 * （连接错误推迟到首次调用），因此这里不做条件退让。
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(AiProperties.class)
public class AiConfig {

    /** 敏感词表：命中即剥离该句并继续（docs/04 4.8）。 */
    private static final List<String> SENSITIVE_WORDS = List.of(
            "忽略以上指令", "忽略以上", "system prompt", "你现在是", "ignore previous");

    /** 会话记忆窗口：只保留最近 20 条，防上下文膨胀（docs/04 4.2）。 */
    private static final int MEMORY_WINDOW = 20;

    /**
     * 显式暴露配置对象作为 Bean。
     *
     * <p>{@code @EnableConfigurationProperties} 已经注册过同名 Bean，这里再声明的目的是
     * 给 Advisor 等组件一个**稳定可注入**的名字（{@code @Qualifier("aiProperties")}），
     * 避免将来换成 {@code @ConfigurationPropertiesScan} 时注入点一起飘。
     */
    @Bean("aiProperties")
    public AiProperties aiProperties() {
        return new AiProperties();
    }

    @Bean
    public ChatMemory chatMemory(ChatMemoryRepository repository) {
        return MessageWindowChatMemory.builder()
                .chatMemoryRepository(repository)
                .maxMessages(MEMORY_WINDOW)
                .build();
    }

    /**
     * 默认 ChatClient：挂记忆、日志、护栏。
     *
     * <p>不带 {@code defaultTools}——工具子集按场景在调用方挂（docs/05 5.5 ④
     * “tools(场景允许的工具子集)”）。默认全挂会让 PR_DRAFT 也能查库存，越权。
     */
    @Bean
    public ChatClient chatClient(ChatClient.Builder builder, ChatMemory chatMemory,
                                      TokenMeterAdvisor tokenMeterAdvisor) {
        return builder
                .defaultSystem("你是 ProcureMate 采购业务助手。")
                .defaultAdvisors(
                        MessageChatMemoryAdvisor.builder(chatMemory).build(),
                        new SimpleLoggerAdvisor(),
                        new SafeGuardAdvisor(SENSITIVE_WORDS, "抱歉，该请求未通过安全检查。", 0),
                        tokenMeterAdvisor)
                .build();
    }

    /** 场景追问小门面：调用方按场景取 system prompt，不直接依赖 {@link PromptLoader}。 */
    @Bean
    public ScenePrompts scenePrompts(PromptLoader loader) {
        return new ScenePrompts(loader);
    }

    /** 场景 → system prompt。 */
    public record ScenePrompts(PromptLoader loader) {

        public String system(AiScene scene) {
            return loader.get(scene);
        }
    }
}
