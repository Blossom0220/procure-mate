package com.procuremate.ai.api;

import com.procuremate.ai.eval.EvalCategory;
import com.procuremate.ai.eval.EvalReport;
import com.procuremate.ai.service.AiEvalService;
import com.procuremate.common.api.Result;
import com.procuremate.common.audit.Audit;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.common.security.Roles;
import com.procuremate.common.security.RequireRole;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 评测入口（T6.1）。
 *
 * <p>只开给 ADMIN：一次全量评测会真的跑 20 条检索，属于运维动作而不是日常功能。
 * 评测本身只读，不提供删除/清库接口。
 */
@RestController
@RequestMapping("/api/v1/ai/eval")
public class AiEvalController {

    private final AiEvalService evalService;

    public AiEvalController(AiEvalService evalService) {
        this.evalService = evalService;
    }

    /** golden set 概览：总数 + 是否具备评测条件，脚本用来先探针再跑全量。 */
    @GetMapping("/cases")
    @RequireRole({Roles.ADMIN})
    public Result<Map<String, Object>> cases() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", evalService.caseCount());
        data.put("modelConfigured", evalService.modelConfigured());
        data.put("reportPath", evalService.reportPath());
        return Result.ok(data);
    }

    /**
     * 跑评测。
     *
     * @param category 可选 {@code TOOL/KB/SCENE/STRUCT}；不传表示全跑
     */
    @PostMapping("/run")
    @RequireRole({Roles.ADMIN})
    @Audit(action = "AI_EVAL_RUN", entityType = "AI_EVAL")
    public Result<EvalReport> run(@RequestParam(required = false) String category) {
        EvalCategory parsed = null;
        if (category != null && !category.isBlank()) {
            parsed = EvalCategory.of(category);
            if (parsed == null) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "不支持的评测类别: " + category + "（可选 TOOL/KB/SCENE/STRUCT）", null);
            }
        }
        return Result.ok(evalService.run(parsed));
    }
}
