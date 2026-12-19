package com.procuremate.ai.api.dto;

import java.util.List;
import java.util.Map;

/**
 * 异常解释响应（docs/03 3.11、docs/04 S-5）。
 *
 * <p>{@code facts} 始终是规则引擎算出的原始事实，模型只能改写解释性文字，
 * 不能改动这里任何一个数字。
 */
public record AnomalyExplainView(
        String summary,
        List<String> possibleCauses,
        List<String> suggestedActions,
        Map<String, Object> facts) {
}
