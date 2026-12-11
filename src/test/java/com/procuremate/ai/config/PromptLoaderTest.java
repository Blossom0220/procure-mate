package com.procuremate.ai.config;

import com.procuremate.ai.AiScene;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 提示词热切换单测（T3.4）。
 *
 * <p>docs/08 T3.4 的验收标准是"改表内 {@code is_active} 后下一次调用生效，无需重启"。
 * 这条承诺的实现方式就是 {@link PromptLoader#get} **每次都查表、不做进程内缓存**，
 * 所以这里不去起 Spring 上下文，直接断言"两次调用各自打到数据库"以及
 * "表里内容变了，返回值跟着变"。
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class PromptLoaderTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    private PromptLoader loader;

    @BeforeEach
    void setUp() {
        // 构造器里的 classpath 装载与 upsert 不应影响本测试，update 默认返回 0 即可。
        lenient().when(jdbcTemplate.queryForList(anyString(), any(Class.class), any()))
                .thenReturn(List.of());
        loader = new PromptLoader(jdbcTemplate);
    }

    @Test
    @DisplayName("classpath 侧 8 个场景模板全部装载")
    void loadsAllClasspathTemplates() {
        assertThat(loader.size()).isEqualTo(AiScene.values().length);
        assertThat(loader.size()).isEqualTo(8);
    }

    @Test
    @DisplayName("表内有内容时优先用表内模板")
    void prefersDatabaseContent() {
        when(jdbcTemplate.queryForList(anyString(), any(Class.class), any()))
                .thenReturn(List.of("这是表里的系统提示词"));

        assertThat(loader.get(AiScene.GENERAL)).isEqualTo("这是表里的系统提示词");
    }

    @Test
    @DisplayName("改表即生效：第二次 get 读到新内容，说明没有进程内缓存")
    void picksUpDatabaseChangeWithoutRestart() {
        when(jdbcTemplate.queryForList(anyString(), any(Class.class), any()))
                .thenReturn(List.of("旧提示词"))
                .thenReturn(List.of("新提示词"));

        assertThat(loader.get(AiScene.ITEM_DEDUPE)).isEqualTo("旧提示词");
        assertThat(loader.get(AiScene.ITEM_DEDUPE)).isEqualTo("新提示词");
        verify(jdbcTemplate, times(2)).queryForList(anyString(), any(Class.class), any());
    }

    @Test
    @DisplayName("表内为空时回落 classpath 模板（不返回空串）")
    void fallsBackToClasspathWhenTableEmpty() {
        when(jdbcTemplate.queryForList(anyString(), any(Class.class), any())).thenReturn(List.of());

        String content = loader.get(AiScene.PR_DRAFT);

        assertThat(content).isNotBlank();
        assertThat(content).contains("采购申请");
    }

    @Test
    @DisplayName("读表异常时回落 classpath，而不是把异常抛给调用方")
    void fallsBackWhenDatabaseFails() {
        when(jdbcTemplate.queryForList(anyString(), any(Class.class), any()))
                .thenThrow(new org.springframework.jdbc.BadSqlGrammarException(
                        null, "select content from as_prompt_template", new java.sql.SQLException("boom")));

        assertThat(loader.get(AiScene.KB_QA)).isNotBlank();
    }
}
