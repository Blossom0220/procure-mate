package com.procuremate.inbound.api;

import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.api.Result;
import com.procuremate.common.audit.Audit;
import com.procuremate.common.security.RequireRole;
import com.procuremate.common.security.Roles;
import com.procuremate.inbound.api.dto.RebuildResult;
import com.procuremate.inbound.api.dto.StockMoveView;
import com.procuremate.inbound.api.dto.StockView;
import com.procuremate.inbound.service.InventoryService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 库存接口。契约见 docs/03 第 3.8 节（3 个端点）。
 *
 * <p>查询对四种角色都开放（看板与采购都需要看库存）；重建是运维动作，仅 ADMIN。
 */
@RestController
@RequestMapping("/api/v1/inventory")
public class InventoryController {

    private final InventoryService inventoryService;

    public InventoryController(InventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    @GetMapping("/stocks")
    public Result<PageResult<StockView>> stocks(
            @RequestParam(required = false) String itemCode,
            @RequestParam(required = false) String warehouseCode,
            @RequestParam(required = false) Boolean onlyBelowSafety,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return Result.ok(inventoryService.stocks(itemCode, warehouseCode, onlyBelowSafety,
                PageQuery.of(page, size)));
    }

    @GetMapping("/moves")
    public Result<PageResult<StockMoveView>> moves(
            @RequestParam(required = false) String itemCode,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return Result.ok(inventoryService.moves(itemCode, from, to, PageQuery.of(page, size)));
    }

    @PostMapping("/rebuild")
    @RequireRole(Roles.ADMIN)
    @Audit(action = "INVENTORY_REBUILD", entityType = "STOCK")
    public Result<RebuildResult> rebuild() {
        return Result.ok(inventoryService.rebuild());
    }
}
