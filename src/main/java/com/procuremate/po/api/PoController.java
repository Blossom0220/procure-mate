package com.procuremate.po.api;

import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.api.Result;
import com.procuremate.common.audit.Audit;
import com.procuremate.common.security.RequireRole;
import com.procuremate.common.security.Roles;
import com.procuremate.po.api.dto.PoCreateRequest;
import com.procuremate.po.api.dto.PoView;
import com.procuremate.po.service.PoService;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 采购订单接口。契约见 docs/03 第 3.7 节（6 个端点）。
 *
 * <p>建单/提交/取消要求 {@link Roles#SOURCING}（采购侧），审批要求 {@link Roles#APPROVER}；
 * 读操作对任意登录用户开放。
 */
@RestController
@RequestMapping("/api/v1/po/orders")
public class PoController {

    private final PoService poService;

    public PoController(PoService poService) {
        this.poService = poService;
    }

    @PostMapping
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER, Roles.BUYER})
    @Audit(action = "PO_CREATE", entityType = "PO", entityId = "#result.data().id()")
    public Result<PoView> create(@RequestBody @Valid PoCreateRequest request) {
        return Result.ok(poService.create(request));
    }

    @GetMapping
    public Result<PageResult<PoView>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String supplierCode,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return Result.ok(poService.list(status, supplierCode, from, to, PageQuery.of(page, size)));
    }

    @GetMapping("/{id}")
    public Result<PoView> detail(@PathVariable Long id) {
        return Result.ok(poService.detail(id));
    }

    @PostMapping("/{id}/submit")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER, Roles.BUYER})
    @Audit(action = "PO_SUBMIT", entityType = "PO", entityId = "#id")
    public Result<PoView> submit(@PathVariable Long id) {
        return Result.ok(poService.submit(id));
    }

    @PostMapping("/{id}/approve")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER})
    @Audit(action = "PO_APPROVE", entityType = "PO", entityId = "#id")
    public Result<PoView> approve(@PathVariable Long id) {
        return Result.ok(poService.approve(id));
    }

    @PostMapping("/{id}/cancel")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER, Roles.BUYER})
    @Audit(action = "PO_CANCEL", entityType = "PO", entityId = "#id")
    public Result<PoView> cancel(@PathVariable Long id) {
        return Result.ok(poService.cancel(id));
    }
}
