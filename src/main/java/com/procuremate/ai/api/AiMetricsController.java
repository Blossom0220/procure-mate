package com.procuremate.ai.api;

import com.procuremate.ai.service.AiMetricsService;
import com.procuremate.common.api.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 指标汇总（T6.2）。
 *
 * <p>登录即可读：数据是脱敏的聚合值（没有 userId、没有问句正文），
 * 采购经理关心"AI 好不好用"时不该还要找管理员要账号。
 */
@RestController
@RequestMapping("/api/v1/ai/metrics")
public class AiMetricsController {

    private final AiMetricsService metricsService;

    public AiMetricsController(AiMetricsService metricsService) {
        this.metricsService = metricsService;
    }

    /**
     * @param days 回看天数，默认 7，夹到 1..90
     */
    @GetMapping("/summary")
    public Result<AiMetricsService.Summary> summary(@RequestParam(required = false) Integer days) {
        return Result.ok(metricsService.summary(days));
    }
}
