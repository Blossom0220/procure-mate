package com.procuremate.ai.config;

import lombok.Getter;
import lombok.Setter;
import com.procuremate.ai.AiScene;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AI 配置（docs/06 6.2、6.4）。
 *
 * <p>注意：这里**不包含** {@code spring.ai.openai.*}——那部分由 Spring AI 的
 * {@code OpenAiAutoConfiguration} 自己绑定到 {@code ChatModel}/{@code EmbeddingModel}。
 * 本类只承接应用自己的一层：功能开关、限额、计价。
 *
 * <p>为什么用可变的 {@code @Setter} 类而不是 record：Spring Boot 的
 * {@code ConfigurationProperties} 对嵌套 record 需要构造器绑定，yml 中
 * {@code ai.feature.pr-draft} 这种 kebab-case 键在 record 上容易绑不上；
 * 可变类绑定最稳，且这个类是配置载体，不是领域对象。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ai")
public class AiProperties {

    /** 当前模型名（仅用于日志与 as_ai_call_log.model；真正的模型由 spring.ai.openai 决定）。 */
    private String modelName = "deepseek-chat";

    private Feature feature = new Feature();
    private Limits limits = new Limits();
    private Pricing pricing = new Pricing();

    /** 场景开关：键为场景码（GENERAL/PR_DRAFT/...），缺省视为开启。 */
    @Getter
    @Setter
    public static class Feature {

        /** 总开关；false 时所有 AI 端点返回 90006。 */
        private boolean enabled = true;

        /** 分场景开关，键为 {@link AiScene#name()}。 */
        private Map<String, Boolean> scenes = new LinkedHashMap<>();

        /**
         * 场景是否可用。总开关关闭时一律 false；未显式配置的场景视为开启，
         * 这样新增场景不会因为忘配 yml 而静默失效。
         */
        public boolean sceneEnabled(AiScene scene) {
            if (!enabled) {
                return false;
            }
            Boolean flag = scenes.get(scene.name());
            return flag == null || flag;
        }
    }

    /** 限额（docs/06 6.4 默认值）。 */
    @Getter
    @Setter
    public static class Limits {

        /** 单次输入最大字符数，超出 90008。 */
        private int maxInputChars = 2000;

        /** 单次对话工具调用上限，超出后强制直接回答。 */
        private int maxToolCalls = 5;

        /** 单用户并发流式会话上限，超出 90010。 */
        private int maxConcurrentPerUser = 2;

        /** 全局日调用上限，0 表示不限，超出 90011。 */
        private int dailyCalls = 2000;

        /** 单次模型调用超时毫秒。 */
        private long timeoutMs = 30_000L;

        /** 输出 token 上限，超出截断（docs/04 4.8 给的是 4000）。 */
        private int maxOutputTokens = 4000;

        /**
         * 输出字符护栏。
         *
         * <p>token 与字符不是一回事：4000 token 的中文可能只有 2000 字，也可能是 8000 字。
         * 这里按"1 token ≈ 2 字符"取保守上界，用于 {@code AiChatService} 的流式截断，
         * 避免把 token 数当字符数用。
         */
        public int getMaxOutputChars() {
            return maxOutputTokens * 2;
        }

        /** 连续失败次数达到该值触发熔断。 */
        private int circuitBreakFailures = 5;

        /** 熔断持续秒数。 */
        private int circuitBreakOpenSeconds = 60;
    }

    /** 计价（仅用于估算成本，写 as_ai_call_log.cost）。 */
    @Getter
    @Setter
    public static class Pricing {

        private double inputPer1k = 0.001;
        private double outputPer1k = 0.002;
    }
}
