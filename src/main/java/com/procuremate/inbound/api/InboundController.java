package com.procuremate.inbound.api;

import com.procuremate.common.api.Result;
import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.audit.Audit;
import com.procuremate.common.security.RequireRole;
import com.procuremate.common.security.Roles;
import com.procuremate.inbound.api.dto.ReceiptCreateRequest;
import com.procuremate.inbound.api.dto.ReceiptListItem;
import com.procuremate.inbound.api.dto.ReceiptPostView;
import com.procuremate.inbound.api.dto.ReceiptView;
import com.procuremate.inbound.service.InboundService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 收货接口。契约见 docs/03 第 3.8 节（3 个端点）。
 *
 * <p>权限矩阵：{@code /inbound/*} 仅 ADMIN 与 WAREHOUSE，采购侧只读不到收货接口。
 */
@RestController
@RequestMapping("/api/v1/inbound/receipts")
public class InboundController {

    private final InboundService inboundService;

    public InboundController(InboundService inboundService) {
        this.inboundService = inboundService;
    }

    @GetMapping
    @RequireRole({Roles.ADMIN, Roles.WAREHOUSE})
    public Result<PageResult<ReceiptListItem>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long poId,
            @RequestParam(required = false) String warehouseCode,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return Result.ok(inboundService.list(status, poId, warehouseCode, keyword, PageQuery.of(page, size)));
    }

    @PostMapping
    @RequireRole({Roles.ADMIN, Roles.WAREHOUSE})
    @Audit(action = "GR_CREATE", entityType = "RECEIPT", entityId = "#result.data().id()")
    public Result<ReceiptView> create(@RequestBody @Valid ReceiptCreateRequest request) {
        return Result.ok(inboundService.create(request));
    }

    @GetMapping("/{id}")
    @RequireRole({Roles.ADMIN, Roles.WAREHOUSE})
    public Result<ReceiptView> detail(@PathVariable Long id) {
        return Result.ok(inboundService.detail(id));
    }

    @PostMapping("/{id}/post")
    @RequireRole({Roles.ADMIN, Roles.WAREHOUSE})
    @Audit(action = "GR_POST", entityType = "RECEIPT", entityId = "#id")
    public Result<ReceiptPostView> post(@PathVariable Long id) {
        return Result.ok(inboundService.post(id));
    }
}
