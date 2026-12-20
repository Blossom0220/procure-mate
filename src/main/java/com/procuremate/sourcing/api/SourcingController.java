package com.procuremate.sourcing.api;

import com.procuremate.common.api.Result;
import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.audit.Audit;
import com.procuremate.common.security.RequireRole;
import com.procuremate.common.security.Roles;
import com.procuremate.sourcing.api.dto.AwardRequest;
import com.procuremate.sourcing.api.dto.ComparisonView;
import com.procuremate.sourcing.api.dto.QuoteRequest;
import com.procuremate.sourcing.api.dto.RfqCreateRequest;
import com.procuremate.sourcing.api.dto.RfqListItem;
import com.procuremate.sourcing.api.dto.RfqView;
import com.procuremate.sourcing.service.SourcingService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 询价比价接口。契约见 docs/03 第 3.6 节（7 个端点）。
 *
 * <p>写操作统一要求 {@link Roles#SOURCING}（ADMIN / BUYER_MANAGER / BUYER），
 * 仓库角色不能询价；读操作对任意登录用户开放（详情里没有成本以外的敏感信息）。
 */
@RestController
@RequestMapping("/api/v1/sourcing/rfqs")
public class SourcingController {

    private final SourcingService sourcingService;

    public SourcingController(SourcingService sourcingService) {
        this.sourcingService = sourcingService;
    }

    @PostMapping
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER, Roles.BUYER})
    @Audit(action = "RFQ_CREATE", entityType = "RFQ", entityId = "#result.data().id()")
    public Result<RfqView> create(@RequestBody @Valid RfqCreateRequest request) {
        return Result.ok(sourcingService.create(request));
    }

    /** 询价单列表（前端开发补充；docs/03 3.6 原有 6 个 RFQ 端点之外新增的只读查询）。 */
    @GetMapping
    public Result<PageResult<RfqListItem>> list(@RequestParam(required = false) Long prId,
                                                 @RequestParam(required = false) String status,
                                                 @RequestParam(required = false) String keyword,
                                                 @RequestParam(required = false) Integer page,
                                                 @RequestParam(required = false) Integer size) {
        return Result.ok(sourcingService.list(prId, status, keyword, PageQuery.of(page, size)));
    }

    @GetMapping("/{id}")
    public Result<RfqView> detail(@PathVariable Long id) {
        return Result.ok(sourcingService.detail(id));
    }

    @PostMapping("/{id}/quotes")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER, Roles.BUYER})
    @Audit(action = "RFQ_QUOTE", entityType = "RFQ", entityId = "#id")
    public Result<RfqView> recordQuote(@PathVariable Long id, @RequestBody @Valid QuoteRequest request) {
        return Result.ok(sourcingService.recordQuote(id, request));
    }

    @GetMapping("/{id}/comparison")
    public Result<ComparisonView> comparison(@PathVariable Long id) {
        return Result.ok(sourcingService.comparison(id));
    }

    @PostMapping("/{id}/award")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER, Roles.BUYER})
    @Audit(action = "RFQ_AWARD", entityType = "RFQ", entityId = "#id")
    public Result<RfqView> award(@PathVariable Long id, @RequestBody @Valid AwardRequest request) {
        return Result.ok(sourcingService.award(id, request));
    }

    @PostMapping("/{id}/close")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER, Roles.BUYER})
    @Audit(action = "RFQ_CLOSE", entityType = "RFQ", entityId = "#id")
    public Result<RfqView> close(@PathVariable Long id) {
        return Result.ok(sourcingService.close(id));
    }
}
