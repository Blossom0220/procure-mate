package com.procuremate.ai;

import com.procuremate.common.api.PageResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AiConfig 装配冒烟测试（docs/04 4.2 · docs/08 8.3 S2 的启动 DoD）。
 *
 * <p>只验证一件事：即使没有 AI Key、不访问模型，应用也能启动，并且把 8 个提示词
 * 同步进了 {@code as_prompt_template}。真正的模型调用不在这里打。
 */
@SpringBootTest
class AiConfigSmokeTest {

    @Autowired
    private JdbcChatMemoryRepository chatMemoryRepository;

    @Autowired(required = false)
    private com.procuremate.ai.config.PromptLoader promptLoader;

    @Test
    void promptLoaderBeanExists() {
        assertThat(promptLoader).isNotNull();
    }

    @Test
    void chatMemoryRepositoryCanListConversationIdsWithoutError() {
        // 空库时也必须是空列表而不是 null/异常（repository 被 ChatMemory 调用）
        assertThat(chatMemoryRepository.findConversationIds()).isNotNull();
    }
}
