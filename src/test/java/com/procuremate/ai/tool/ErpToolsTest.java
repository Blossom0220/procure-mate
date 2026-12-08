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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

/**
 * T2.2 DoD：9 个只读 Tool 每个都有单测，且工具内异常必须被吃掉（返回空或结构化错误，
 * 不能把异常抛给调用链）。
 */
@ExtendWith(MockitoExtension.class)
class ErpToolsTest {

    @Mock
    private MdmService mdmService;
    @Mock
    private InventoryService inventoryService;
    @Mock
    private PrService prService;
    @Mock
    private PoService poService;

    @InjectMocks
    private ErpTools tools;

    // ---------------------------------------------------------------- 主数据

    @Test
    void searchItem_mapsToBriefWithMax5() {
        ItemView item = new ItemView(1L, "CAP-0402-10UF-25V", "0402 10uF 25V", "0402 10uF",
                "ELEC-CAP-0402", "PCS", BigDecimal.ZERO, true, null);
        when(mdmService.items(eq("0402"), isNull(), eq(true), any(PageQuery.class), isNull()))
                .thenReturn(PageResult.of(List.of(item), 1, 1, 5));

        List<ErpTools.ItemBrief> result = tools.searchItem("0402");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).itemCode()).isEqualTo("CAP-0402-10UF-25V");
        assertThat(result.get(0).itemName()).isEqualTo("0402 10uF 25V");
        assertThat(result.get(0).unit()).isEqualTo("PCS");
    }

    @Test
    void searchItem_returnsEmptyOnServiceFailure() {
        when(mdmService.items(any(), any(), any(), any(PageQuery.class), any()))
                .thenThrow(new IllegalStateException("db down"));

        assertThat(tools.searchItem("x")).isEmpty();
    }

    @Test
    void getItem_returnsNullWhenMissing() {
        when(mdmService.item("NOPE")).thenReturn(null);

        assertThat(tools.getItem("NOPE")).isNull();
    }

    @Test
    void getPriceStats_defaultsTo12Months() {
        PriceStats stats = new PriceStats("CAP-0402-10UF-25V", 12, BigDecimal.ONE,
                BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, LocalDate.now(), 3);
        when(mdmService.priceStats("CAP-0402-10UF-25V", 12)).thenReturn(stats);

        assertThat(tools.getPriceStats("CAP-0402-10UF-25V", null).sampleCount()).isEqualTo(3);
    }

    @Test
    void listSuppliersByCategory_mapsToBrief() {
        SupplierView supplier = new SupplierView(1L, "SUP0001", "华东电子", "张伟", "13800001001",
                30, 7, new BigDecimal("4.5"), true, List.of("ELEC-CAP-0402"));
        when(mdmService.suppliers(isNull(), eq("ELEC-CAP-0402"), eq(true), any(PageQuery.class)))
                .thenReturn(PageResult.of(List.of(supplier), 1, 1, 10));

        List<ErpTools.SupplierBrief> result = tools.listSuppliersByCategory("ELEC-CAP-0402");

        assertThat(result).singleElement().satisfies(brief -> {
            assertThat(brief.supplierCode()).isEqualTo("SUP0001");
            assertThat(brief.leadTimeDays()).isEqualTo(7);
        });
    }

    @Test
    void getSupplierScore_delegates() {
        SupplierScore score = new SupplierScore("SUP0001", BigDecimal.ONE, BigDecimal.ONE, 4, 7.5);
        when(mdmService.supplierScore("SUP0001")).thenReturn(score);

        assertThat(tools.getSupplierScore("SUP0001").orderCount()).isEqualTo(4);
    }

    // ---------------------------------------------------------------- 库存

    @Test
    void getStock_exposesBelowSafetyFlag() {
        StockView stock = new StockView("CAP-0402-10UF-25V", "0402 10uF 25V", "WH-SZ",
                new BigDecimal("1200"), BigDecimal.ZERO, new BigDecimal("1200"),
                new BigDecimal("5000"), true);
        when(inventoryService.stocks(eq("CAP-0402-10UF-25V"), isNull(), isNull(), any(PageQuery.class)))
                .thenReturn(PageResult.of(List.of(stock), 1, 1, 20));

        List<Map<String, Object>> rows = tools.getStock("CAP-0402-10UF-25V", null);

        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.get("belowSafety")).isEqualTo(true);
            assertThat(row.get("available")).isEqualTo(new BigDecimal("1200"));
        });
    }

    // ---------------------------------------------------------------- 单据

    @Test
    void getRequisition_returnsStructuredErrorWhenMissing() {
        when(prService.list(any(), eq("PR-NOPE"), any(), any(), any(), any(PageQuery.class)))
                .thenReturn(PageResult.of(List.of(), 0, 1, 5));

        Map<String, Object> result = tools.getRequisition("PR-NOPE");

        assertThat(result.get("code")).isEqualTo("10004");
        assertThat(result.get("error").toString()).contains("PR-NOPE");
    }

    @Test
    void getRequisition_returnsSummary() {
        PrView pr = pr("PR20261201001", "PENDING_APPROVAL", new BigDecimal("2000"), 2);
        when(prService.list(any(), eq("PR20261201001"), any(), any(), any(), any(PageQuery.class)))
                .thenReturn(PageResult.of(List.of(pr), 1, 1, 5));

        Map<String, Object> result = tools.getRequisition("PR20261201001");

        assertThat(result.get("no")).isEqualTo("PR20261201001");
        assertThat(result.get("lineCount")).isEqualTo(2);
    }

    @Test
    void getOrder_returnsStructuredErrorWhenMissing() {
        when(poService.list(any(), any(), any(), any(), any(PageQuery.class)))
                .thenReturn(PageResult.of(List.of(), 0, 1, 100));

        assertThat(tools.getOrder("PO-NOPE").get("code")).isEqualTo("10004");
    }

    @Test
    void getOpenOrders_sortsByExpectDateAndSkipsDraft() {
        PoView overdue = po("PO20261201001", PoStatus.APPROVED, LocalDate.now().minusDays(3));
        PoView future = po("PO20261201002", PoStatus.PARTIAL_RECEIVED, LocalDate.now().plusDays(5));
        PoView draft = po("PO20261201003", PoStatus.DRAFT, LocalDate.now().minusDays(9));
        when(poService.list(any(), any(), any(), any(), any(PageQuery.class)))
                .thenReturn(PageResult.of(List.of(future, draft, overdue), 3, 1, 50));

        List<Map<String, Object>> result = tools.getOpenOrders(null, null);

        assertThat(result).extracting(row -> row.get("no"))
                .containsExactly("PO20261201001", "PO20261201002");
        assertThat(result.get(0).get("overdueDays")).isEqualTo(3L);
    }

    @Test
    void getOpenOrders_returnsEmptyOnServiceFailure() {
        when(poService.list(any(), any(), any(), any(), any(PageQuery.class)))
                .thenThrow(new IllegalStateException("boom"));

        assertThat(tools.getOpenOrders(null, null)).isEmpty();
    }

    // ---------------------------------------------------------------- 夹具

    private static PrView pr(String no, String status, BigDecimal total, int lineCount) {
        List<PrView.PrLineView> lines = java.util.stream.IntStream.rangeClosed(1, lineCount)
                .mapToObj(i -> new PrView.PrLineView(i, 1L, "ITEM-" + i, "物料" + i,
                        BigDecimal.ONE, "PCS", new BigDecimal("1000"), new BigDecimal("1000"),
                        "测试用途"))
                .toList();
        return new PrView(1L, no, "IT", 1L, "张三", status, LocalDate.now().plusDays(7),
                total, "MANUAL", null, null, 0, lines);
    }

    private static PoView po(String no, String status, LocalDate expectDate) {
        PoView.PoLineView line = new PoView.PoLineView(1L, 1, 1L, "ITEM-1", "物料1",
                BigDecimal.ONE, new BigDecimal("1000"), new BigDecimal("1000"), BigDecimal.ZERO, expectDate);
        return new PoView(1L, no, "SUP0001", "华东电子", null, null, null, status,
                LocalDate.now().minusDays(10), new BigDecimal("1000"), "CNY", 30, "MANUAL", null,
                BigDecimal.ZERO, List.of(line), "张三", null, 0);
    }
}
