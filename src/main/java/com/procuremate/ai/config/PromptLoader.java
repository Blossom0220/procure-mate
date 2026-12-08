package com.procuremate.ai.config;

import com.procuremate.ai.AiScene;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 提示词装载器（docs/04 4.4）。
 *
 * <p>启动时把 {@code classpath:prompts/<scene>.st} 读入内存，并尝试
 * upsert 到 {@code as_prompt_template}（{@code version=1, is_active=true}），
 * 运行时优先读表——这样运维改表即可热改提示词，无需重启。
 *
 * <p>**读表失败不阻断启动**：模板表只是覆盖层，classpath 是兜底。
 * 这在"模型不可用时应用仍能启动"的硬性要求下尤其重要（docs/06 6.5）。
 */
@Slf4j
@Component
public class PromptLoader {

    private static final String BASE_PATH = "prompts/";

    private final JdbcTemplate jdbcTemplate;

    /** 内存副本：即使表里没有或读取失败，也有稳定内容可用。 */
    private final Map<AiScene, String> classpathTemplates;

    public PromptLoader(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.classpathTemplates = loadAll();
        syncToDatabase();
    }

    /**
     * 取场景模板。优先查表（{@code is_active=1} 且 {@code version} 最大），
     * 查不到回落到 classpath；两者都没有返回空串而不是抛异常——
     * 缺模板是配置问题，不该让对话端点 500。
     */
    public String get(AiScene scene) {
        try {
            List<String> rows = jdbcTemplate.queryForList(
                    "select content from as_prompt_template "
                            + "where scene = ? and is_active = 1 order by version desc limit 1",
                    String.class, scene.name());
            if (!rows.isEmpty() && rows.get(0) != null && !rows.get(0).isBlank()) {
                return rows.get(0);
            }
        } catch (RuntimeException e) {
            log.debug("读取提示词表失败，回落到 classpath: scene={}, err={}", scene, e.toString());
        }
        return classpathTemplates.getOrDefault(scene, "");
    }

    /** 供测试与健康检查断言：classpath 侧共装载了几个模板。 */
    public int size() {
        return classpathTemplates.size();
    }

    private Map<AiScene, String> loadAll() {
        Map<AiScene, String> map = new EnumMap<>(AiScene.class);
        for (AiScene scene : AiScene.values()) {
            String path = BASE_PATH + scene.promptName() + ".st";
            ClassPathResource resource = new ClassPathResource(path);
            if (!resource.exists()) {
                log.warn("提示词模板缺失: {}（场景 {} 将使用空 system prompt）", path, scene);
                continue;
            }
            try (InputStream in = resource.getInputStream()) {
                map.put(scene, new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new UncheckedIOException("读取提示词失败: " + path, e);
            }
        }
        return Collections.unmodifiableMap(map);
    }

    /**
     * 把 classpath 模板同步进 {@code as_prompt_template}。
     *
     * <p>用 {@code insert ... on duplicate key update}：库已存在同 (scene,version)
     * 时只刷新内容，不制造新版本——版本推进是人工动作，不是每次启动。
     */
    private void syncToDatabase() {
        for (Map.Entry<AiScene, String> entry : classpathTemplates.entrySet()) {
            try {
                jdbcTemplate.update("""
                        insert into as_prompt_template (scene, version, content, is_active)
                        values (?, 1, ?, 1)
                        on duplicate key update content = values(content), is_active = 1
                        """, entry.getKey().name(), entry.getValue());
            } catch (RuntimeException e) {
                log.warn("提示词同步入库失败（不影响启动）: scene={}, err={}",
                        entry.getKey(), e.toString());
            }
        }
        log.info("提示词装载完成: classpath={} 个场景", classpathTemplates.size());
    }
}
