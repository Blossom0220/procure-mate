package com.procuremate.ai.tool;

import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.inbound.api.dto.StockView;
import com.procuremate.inbound.service.InventoryService;
import com.procuremate.mdm.api.dto.ItemView;
import com.procuremate.mdm.api.dto.PriceStats;
import com.procuremate.mdm.api.dto.SupplierScore;
import com.procuremate.mdm.api.dto.SupplierView;
import com.procuremate.mdm.service.MdmService;
import com.procuremate.po.api.dto.PoView;
import com.procuremate.po.domain.PoStatus;
import com.procuremate.po.service.PoService;
import com.procuremate.pr.api.dto.PrView;
import com.procuremate.pr.service.PrService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 9 个只读 ERP 工具（docs/04 4.3，T2.2）。
 *
 * <p>硬约束（违反任何一条都算 bug）：
 * <ol>
 *   <li>**只读**：不出现 save/update/delete，也不开事务；</li>
 *   <li>**返回精简 DTO**：每项 ≤20 行，字段只留模型回答需要的；</li>
 *   <li>**异常必须捕获**：工具抛异常会让整个对话失败，统一返回
 *       {@code {"error": "...", "code": "..."}} 结构化结果；</li>
 *   <li>**不返回 JPA 实体**：一律转成 record 或 Map。</li>
 * </ol>
 *
 * <p>为什么注入具体 Service 而不是 docs 里画的 {@code *ModuleApi}：本项目没有
 * ModuleApi 接口层（S0 就没有建），Service 的读方法本身就是只读契约，多包一层
 * 接口只会增加维护面。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ErpTools {

    /** 单工具返回上限（docs/04 4.3）。 */
    private static final int MAX_ROWS = 20;

    private final MdmService mdmService;
    private final InventoryService inventoryService;
    private final PrService prService;
    private final PoService poService;

    // ---------------------------------------------------------------- 主数据

    @Tool(description = "按关键词模糊查询物料，返回最多5条候选，含物料编码、名称、规格、单位")
    public List<ItemBrief> searchItem(
            @ToolParam(description = "物料名称、编码或规格关键词，如 0402 10uF") String keyword) {
        try {
            PageResult<ItemView> page = mdmService.items(keyword, null, true,
                    new PageQuery(1, 5), null);
            return page.items().stream().map(ErpTools::toBrief).toList();
        } catch (RuntimeException e) {
            log.warn("searchItem 失败: {}", e.toString());
            return List.of();
        }
    }

    @Tool(description = "按物料编码查询单个物料，包含编码、名称、规格、单位；不存在时返回空")
    public ItemBrief getItem(
            @ToolParam(description = "物料编码，如 CAP-0402-10UF-25V") String itemCode) {
        try {
            ItemView view = mdmService.item(itemCode);
            return view == null ? null : toBrief(view);
        } catch (RuntimeException e) {
            log.warn("getItem 失败: {}", e.toString());
            return null;
        }
    }

    @Tool(description = "查询物料历史采购价格统计，返回平均价、最低价、最高价、最近价与样本数")
    public PriceStats getPriceStats(
            @ToolParam(description = "物料编码") String itemCode,
            @ToolParam(description = "统计月数，默认12", required = false) Integer months) {
        try {
            return mdmService.priceStats(itemCode, months == null ? 12 : months);
        } catch (RuntimeException e) {
            log.warn("getPriceStats 失败: {}", e.toString());
            return null;
        }
    }

    @Tool(description = "按品类编码查询可用的供应商，返回最多10条，含编码、名称、账期、交货天数")
    public List<SupplierBrief> listSuppliersByCategory(
            @ToolParam(description = "品类编码，如 ELEC-CAP-0402") String categoryCode) {
        try {
            PageResult<SupplierView> page = mdmService.suppliers(null, categoryCode, true,
                    new PageQuery(1, 10));
            return page.items().stream().map(ErpTools::toBrief).toList();
        } catch (RuntimeException e) {
            log.warn("listSuppliersByCategory 失败: {}", e.toString());
            return List.of();
        }
    }

    @Tool(description = "查询供应商履约绩效，返回准时率、质量合格率、订单数与平均交货天数")
    public SupplierScore getSupplierScore(
            @ToolParam(description = "供应商编码，如 SUP0001") String supplierCode) {
        try {
            return mdmService.supplierScore(supplierCode);
        } catch (RuntimeException e) {
            log.warn("getSupplierScore 失败: {}", e.toString());
            return null;
        }
    }

    // ---------------------------------------------------------------- 库存

    @Tool(description = "查询物料库存，返回现存、分配、可用、安全库存与是否低于安全线")
    public List<Map<String, Object>> getStock(
            @ToolParam(description = "物料编码") String itemCode,
            @ToolParam(description = "仓库编码，可选", required = false) String warehouseCode) {
        try {
            List<StockView> rows = inventoryService.stocks(itemCode, blankToNull(warehouseCode), null,
                    new PageQuery(1, MAX_ROWS)).items();
            List<Map<String, Object>> result = new ArrayList<>(rows.size());
            for (StockView row : rows) {
                result.add(Map.of(
                        "itemCode", row.itemCode(),
                        "warehouseCode", row.warehouseCode(),
                        "onHand", row.onHand(),
                        "available", row.available(),
                        "safetyStock", row.safetyStock(),
                        "belowSafety", row.belowSafety()));
            }
            return result;
        } catch (RuntimeException e) {
            log.warn("getStock 失败: {}", e.toString());
            return List.of();
        }
    }

    // ---------------------------------------------------------------- 单据

    @Tool(description = "按单号查询采购申请，返回单号、状态、总金额与明细行数")
    public Map<String, Object> getRequisition(
            @ToolParam(description = "采购申请单号，如 PR20261201001") String no) {
        try {
            PrView view = findRequisition(no);
            if (view == null) {
                return ErpTools.error("未找到采购申请: " + no, "10004");
            }
            return Map.of(
                    "no", view.no(),
                    "status", view.status(),
                    "totalAmount", view.totalAmount() == null ? BigDecimal.ZERO : view.totalAmount(),
                    "lineCount", view.lines() == null ? 0 : view.lines().size());
        } catch (RuntimeException e) {
            log.warn("getRequisition 失败: {}", e.toString());
            return ErpTools.error(e.toString(), "10001");
        }
    }

    @Tool(description = "按单号查询采购订单，返回单号、状态、供应商、总金额与收货进度")
    public Map<String, Object> getOrder(
            @ToolParam(description = "采购订单单号，如 PO20261201001") String no) {
        try {
            PoView view = findOrder(no);
            if (view == null) {
                return ErpTools.error("未找到采购订单: " + no, "10004");
            }
            return Map.of(
                    "no", view.no(),
                    "status", view.status(),
                    "supplierName", view.supplierName() == null ? "" : view.supplierName(),
                    "totalAmount", view.totalAmount() == null ? BigDecimal.ZERO : view.totalAmount(),
                    "receivedRatio", view.receiveProgress() == null ? BigDecimal.ZERO : view.receiveProgress());
        } catch (RuntimeException e) {
            log.warn("getOrder 失败: {}", e.toString());
            return ErpTools.error(e.toString(), "10001");
        }
    }

    @Tool(description = "查询未收货的采购订单，按期望到货日期排序，返回最多10条")
    public List<Map<String, Object>> getOpenOrders(
            @ToolParam(description = "供应商编码，可选", required = false) String supplierCode,
            @ToolParam(description = "返回条数，默认10，最多10", required = false) Integer limit) {
        try {
            int size = limit == null ? 10 : Math.min(Math.max(limit, 1), 10);
            PageResult<PoView> page = poService.list(null, blankToNull(supplierCode), null, null,
                    new PageQuery(1, 50));
            LocalDate today = LocalDate.now();
            List<Map<String, Object>> result = new ArrayList<>();
            page.items().stream()
                    .filter(po -> PoStatus.APPROVED.equals(po.status())
                            || PoStatus.PARTIAL_RECEIVED.equals(po.status()))
                    .sorted(Comparator.comparing((PoView po) -> {
                        LocalDate expect = firstExpectDate(po);
                        return expect == null ? LocalDate.MAX : expect;
                    }))
                    .limit(size)
                    .forEach(po -> {
                        LocalDate expect = firstExpectDate(po);
                        result.add(Map.of(
                                "no", po.no(),
                                "supplierName", po.supplierName() == null ? "" : po.supplierName(),
                                "expectDate", expect == null ? "" : expect.toString(),
                                "overdueDays", expect == null ? 0
                                        : Math.max(0, ChronoUnit.DAYS.between(expect, today))));
                    });
            return result;
        } catch (RuntimeException e) {
            log.warn("getOpenOrders 失败: {}", e.toString());
            return List.of();
        }
    }

    // ---------------------------------------------------------------- 内部

    private PrView findRequisition(String no) {
        String key = blankToNull(no);
        if (key == null) {
            return null;
        }
        PageResult<PrView> page = prService.list(null, key, null, null, null, new PageQuery(1, 5));
        return page.items().stream()
                .filter(v -> v.no() != null && v.no().equalsIgnoreCase(key))
                .findFirst()
                .orElse(null);
    }

    private PoView findOrder(String no) {
        String key = blankToNull(no);
        if (key == null) {
            return null;
        }
        PageResult<PoView> page = poService.list(null, null, null, null, new PageQuery(1, 100));
        return page.items().stream()
                .filter(v -> v.no() != null && v.no().equalsIgnoreCase(key))
                .findFirst()
                .orElse(null);
    }

    private static LocalDate firstExpectDate(PoView po) {
        if (po.lines() == null || po.lines().isEmpty()) {
            return null;
        }
        return po.lines().stream()
                .map(PoView.PoLineView::expectDate)
                .filter(java.util.Objects::nonNull)
                .min(LocalDate::compareTo)
                .orElse(null);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static ItemBrief toBrief(ItemView view) {
        return new ItemBrief(view.code(), view.name(), view.spec(), view.unit());
    }

    private static SupplierBrief toBrief(SupplierView view) {
        return new SupplierBrief(view.code(), view.name(), view.paymentTerms(), view.leadTimeDays());
    }

    /** 物料精简视图（≤4 字段，模型够用且不超 token 预算）。 */
    public record ItemBrief(String itemCode, String itemName, String spec, String unit) {
    }

    /** 供应商精简视图。 */
    public record SupplierBrief(String supplierCode, String supplierName,
                                Integer paymentTerms, Integer leadTimeDays) {
    }

    /**
     * 结构化错误返回：工具内部异常不应让对话中断。Spring AI 的
     * DefaultToolCallingManager 会把异常包成 ToolExecutionException 并交给
     * ExceptionProcessor，我们这里更早一步吃掉，返回结构化错误让模型自己措辞。
     */
    public static Map<String, Object> error(String message, String code) {
        return Map.of("error", message, "code", code);
    }
}
