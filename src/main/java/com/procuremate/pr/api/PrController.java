package com.procuremate.pr.api;

import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.api.Result;
import com.procuremate.common.audit.Audit;
import com.procuremate.common.security.AuthPrincipal;
import com.procuremate.common.security.RequireRole;
import com.procuremate.common.security.Roles;
import com.procuremate.pr.api.dto.PrApproveRequest;
import com.procuremate.pr.api.dto.PrRequest;
import com.procuremate.pr.api.dto.PrView;
import com.procuremate.pr.service.PrService;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 需求申请接口。契约见 docs/03 第 3.5 节（7 个端点）。
 *
 * <p>创建与编辑支持 {@code Idempotency-Key}，由全局
 * {@link com.procuremate.common.idempotency.IdempotencyFilter} 处理，这里不感知。
 */
@RestController
@RequestMapping("/api/v1/pr/requisitions")
public class PrController {

    private final PrService prService;

    public PrController(PrService prService) {
        this.prService = prService;
    }

    @PostMapping
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER, Roles.BUYER})
    @Audit(action = "PR_CREATE", entityType = "PR", entityId = "#result.data().id()")
    public Result<PrView> create(@RequestBody @Valid PrRequest request,
                                 @AuthenticationPrincipal AuthPrincipal principal) {
        return Result.ok(prService.create(request, principal.userId(), principal.deptCode(), "MANUAL"));
    }

    @GetMapping
    public Result<PageResult<PrView>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String deptCode,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return Result.ok(prService.list(status, keyword, deptCode, from, to, PageQuery.of(page, size)));
    }

    @GetMapping("/{id}")
    public Result<PrView> detail(@PathVariable Long id) {
        return Result.ok(prService.detail(id));
    }

    @PutMapping("/{id}")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER, Roles.BUYER})
    @Audit(action = "PR_UPDATE", entityType = "PR", entityId = "#id")
    public Result<PrView> update(@PathVariable Long id, @RequestBody @Valid PrRequest request) {
        return Result.ok(prService.update(id, request));
    }

    @PostMapping("/{id}/submit")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER, Roles.BUYER})
    @Audit(action = "PR_SUBMIT", entityType = "PR", entityId = "#id")
    public Result<PrView> submit(@PathVariable Long id) {
        return Result.ok(prService.submit(id));
    }

    @PostMapping("/{id}/approve")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER})
    @Audit(action = "PR_APPROVE", entityType = "PR", entityId = "#id")
    public Result<PrView> approve(@PathVariable Long id,
                                  @RequestBody @Valid PrApproveRequest request) {
        return Result.ok(prService.approve(id, request));
    }

    @PostMapping("/{id}/cancel")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER, Roles.BUYER})
    @Audit(action = "PR_CANCEL", entityType = "PR", entityId = "#id")
    public Result<PrView> cancel(@PathVariable Long id) {
        return Result.ok(prService.cancel(id));
    }
}
