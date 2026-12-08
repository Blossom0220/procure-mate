package com.procuremate.ai;

import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 会话记忆仓库：直连 {@code as_message} 的 {@link ChatMemoryRepository} 实现。
 *
 * <p>为什么自己写而不上 Spring AI 的 Jdbc 版：核对过 1.1.0 的 BOM，**没有**
 * {@code spring-ai-jdbc} 工件（m2 里不存在，官方到 1.1 仍未发布）。而批量 upsert
 * 的语义每个库都不同，自己写 60 行比引一个不存在的东西靠谱。
 *
 * <p>存什么：只回放 {@code user} 与 {@code assistant} 两类角色。{@code tool}
 * 角色的消息是模型内部中间产物，回放会污染上下文，且 {@code tool_calls} 的 JSON
 * 结构 Spring AI 不回填，读回来也用不了。
 *
 * <p>取多少：按 {@code id} 倒序取最近 20 条后再翻成时间正序——模型要的是
 * "最近 N 条按时间顺序"。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JdbcChatMemoryRepository implements ChatMemoryRepository {

    /** 记忆窗口上限，与 AiConfig#MEMORY_WINDOW 保持一致。 */
    private static final int FETCH_LIMIT = 20;

    private final JdbcTemplate jdbcTemplate;

    @Override
    public List<String> findConversationIds() {
        return jdbcTemplate.query("""
                select distinct conversation_id from as_message
                """, (rs, rowNum) -> rs.getString(1));
    }

    @Override
    public List<Message> findByConversationId(String conversationId) {
        Long id = parseId(conversationId);
        if (id == null) {
            return List.of();
        }
        try {
            List<String[]> rows = jdbcTemplate.query("""
                    select role, coalesce(content, '')
                      from (select role, content, id from as_message
                             where conversation_id = ? and role in ('user','assistant')
                             order by id desc limit ?) t
                     order by id asc
                    """,
                    (rs, i) -> new String[]{rs.getString(1), rs.getString(2)},
                    id, FETCH_LIMIT);
            List<Message> messages = new ArrayList<>(rows.size());
            for (String[] row : rows) {
                String text = row[1] == null ? "" : row[1];
                messages.add("assistant".equals(row[0])
                        ? new AssistantMessage(text)
                        : new UserMessage(text));
            }
            return messages;
        } catch (RuntimeException e) {
            log.warn("读取会话记忆失败（按空记忆处理）: conv={}, err={}", conversationId, e.toString());
            return List.of();
        }
    }

    /**
     * 记忆是**只读派生视图**：消息落库由 {@code AiChatService} 负责（它还要带 token
     * 统计与引用），这里再写一遍会重复。故两个写方法都是空实现。
     */
    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        // 故意的空实现，见类注释
    }

    @Override
    public void deleteByConversationId(String conversationId) {
        // 会话删除走 as_conversation 的级联外键，这里不需要删
    }

    private Long parseId(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(conversationId.strip());
        } catch (NumberFormatException e) {
            log.debug("非数字会话 ID，忽略记忆: {}", conversationId);
            return null;
        }
    }

    /** 场景未注册时的统一异常（90009）。 */
    public static BizException unsupportedScene() {
        return new BizException(ErrorCode.AI_SCENE_UNSUPPORTED);
    }
}
