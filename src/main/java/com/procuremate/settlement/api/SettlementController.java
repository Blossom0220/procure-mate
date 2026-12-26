package com.procuremate.settlement.api;

import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.api.Result;
import com.procuremate.common.audit.Audit;
import com.procuremate.common.security.RequireRole;
import com.procuremate.common.security.Roles;
import com.procuremate.settlement.api.dto.InvoiceRegisterRequest;
import com.procuremate.settlement.api.dto.InvoiceListItem;
import com.procuremate.settlement.api.dto.InvoiceView;
import com.procuremate.settlement.api.dto.MatchView;
import com.procuremate.settlement.service.SettlementService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 对账接口。契约见 docs/03 第 3.9 节（3 个端点）。
 *
 * <p>登记与匹配要求采购经理或管理员（对账是审批链下游动作），详情对任意登录用户开放。
 */
@RestController
@RequestMapping("/api/v1/settlement/invoices")
public class SettlementController {

    private final SettlementService settlementService;

    public SettlementController(SettlementService settlementService) {
        this.settlementService = settlementService;
    }

    @GetMapping
    public Result<PageResult<InvoiceListItem>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long poId,
            @RequestParam(required = false) String supplierCode,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return Result.ok(settlementService.list(status, poId, supplierCode, keyword,
                PageQuery.of(page, size)));
    }

    @PostMapping
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER})
    @Audit(action = "INVOICE_REGISTER", entityType = "INVOICE", entityId = "#result.data().id()")
    public Result<InvoiceView> register(@RequestBody @Valid InvoiceRegisterRequest request) {
        return Result.ok(settlementService.register(request));
    }

    @PostMapping("/{id}/match")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER})
    @Audit(action = "INVOICE_MATCH", entityType = "INVOICE", entityId = "#id")
    public Result<MatchView> match(@PathVariable Long id) {
        return Result.ok(settlementService.match(id));
    }

    @GetMapping("/{id}")
    public Result<InvoiceView> detail(@PathVariable Long id) {
        return Result.ok(settlementService.detail(id));
    }
}
