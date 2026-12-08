package com.procuremate.mdm.api;

import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.api.Result;
import com.procuremate.common.security.AuthPrincipal;
import com.procuremate.common.security.RequireRole;
import com.procuremate.common.security.Roles;
import com.procuremate.mdm.api.dto.CategoryNode;
import com.procuremate.mdm.api.dto.ItemRequest;
import com.procuremate.mdm.api.dto.ItemView;
import com.procuremate.mdm.api.dto.PriceStats;
import com.procuremate.mdm.api.dto.SupplierRequest;
import com.procuremate.mdm.api.dto.SupplierScore;
import com.procuremate.mdm.api.dto.SupplierView;
import com.procuremate.mdm.service.MdmService;
import com.procuremate.common.audit.Audit;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 主数据接口。契约见 docs/03 第 3.4 节（10 个端点）。
 */
@RestController
@RequestMapping("/api/v1/mdm")
public class MdmController {

    private final MdmService mdmService;

    public MdmController(MdmService mdmService) {
        this.mdmService = mdmService;
    }

    @GetMapping("/categories")
    public Result<List<CategoryNode>> categories() {
        return Result.ok(mdmService.categoryTree());
    }

    @GetMapping("/items")
    public Result<PageResult<ItemView>> items(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String categoryCode,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return Result.ok(mdmService.items(keyword, categoryCode, enabled,
                PageQuery.of(page, size), principal == null ? null : principal.visibleCategories()));
    }

    @GetMapping("/items/{code}")
    public Result<ItemView> item(@PathVariable String code) {
        return Result.ok(mdmService.item(code));
    }

    @PostMapping("/items")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER})
    @Audit(action = "MDM_ITEM_CREATE", entityType = "ITEM", entityId = "#result.data().code()")
    public Result<ItemView> createItem(@RequestBody @Valid ItemRequest request) {
        return Result.ok(mdmService.createItem(request));
    }

    @PutMapping("/items/{code}")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER})
    @Audit(action = "MDM_ITEM_UPDATE", entityType = "ITEM", entityId = "#code")
    public Result<ItemView> updateItem(@PathVariable String code,
                                       @RequestBody @Valid ItemRequest request) {
        return Result.ok(mdmService.updateItem(code, request));
    }

    @GetMapping("/items/{code}/price-stats")
    public Result<PriceStats> priceStats(@PathVariable String code,
                                         @RequestParam(defaultValue = "12") int months) {
        return Result.ok(mdmService.priceStats(code, months));
    }

    @GetMapping("/suppliers")
    public Result<PageResult<SupplierView>> suppliers(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String categoryCode,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return Result.ok(mdmService.suppliers(keyword, categoryCode, enabled, PageQuery.of(page, size)));
    }

    @GetMapping("/suppliers/{code}")
    public Result<SupplierView> supplier(@PathVariable String code) {
        return Result.ok(mdmService.supplier(code));
    }

    @GetMapping("/suppliers/{code}/score")
    public Result<SupplierScore> supplierScore(@PathVariable String code) {
        return Result.ok(mdmService.supplierScore(code));
    }

    @PostMapping("/suppliers")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER})
    @Audit(action = "MDM_SUPPLIER_CREATE", entityType = "SUPPLIER", entityId = "#result.data().code()")
    public Result<SupplierView> createSupplier(@RequestBody @Valid SupplierRequest request) {
        return Result.ok(mdmService.createSupplier(request));
    }
}
