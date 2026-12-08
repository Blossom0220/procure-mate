package com.procuremate.inbound.service;

import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.inbound.api.dto.RebuildResult;
import com.procuremate.inbound.api.dto.StockMoveView;
import com.procuremate.inbound.api.dto.StockView;
import com.procuremate.inbound.infra.StockStore;
import com.procuremate.inbound.infra.StockStore.MoveRow;
import com.procuremate.inbound.infra.StockStore.StockRow;
import com.procuremate.inbound.infra.StockStore.SumRow;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 库存服务单测：分页映射、可用量/安全库存标记、重建清空后再回填的调用形状。
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class InventoryServiceTest {

    @Mock
    private StockStore store;

    @InjectMocks
    private InventoryService inventoryService;

    @Test
    @DisplayName("库存列表：可用量 = 在库 - 占用，低于安全库存打标，分页参数透传（去空格）")
    void stocksMapsAndPages() {
        when(store.countStocks(nullable(String.class), nullable(String.class), nullable(Boolean.class))).thenReturn(2L);
        when(store.pageStocks(nullable(String.class), nullable(String.class), nullable(Boolean.class),
                anyInt(), anyInt())).thenReturn(List.of(
                stock(1L, "CAP-0402", "贴片电容", "100.0000", "20.0000", "50.0000"),
                stock(2L, "RES-0603", "贴片电阻", "10.0000", "0.0000", "50.0000")));

        PageResult<StockView> page = inventoryService.stocks(" CAP ", "", null, PageQuery.of(1, 20));

        assertThat(page.total()).isEqualTo(2L);
        assertThat(page.items()).hasSize(2);
        assertThat(page.items().get(0).available()).isEqualByComparingTo("80.0000");
        assertThat(page.items().get(0).belowSafety()).isFalse();
        assertThat(page.items().get(1).available()).isEqualByComparingTo("10.0000");
        assertThat(page.items().get(1).belowSafety()).isTrue();
        // 0 基页 → offset 0；编码已 trim
        verify(store).pageStocks("CAP", "", null, 0, 20);
    }

    @Test
    @DisplayName("库存列表：onlyBelowSafety=true 一路透传到 SQL 过滤条件")
    void stocksPassesSafetyFilter() {
        when(store.pageStocks(nullable(String.class), nullable(String.class), nullable(Boolean.class),
                anyInt(), anyInt())).thenReturn(List.of());

        PageResult<StockView> page = inventoryService.stocks(null, "WH01", Boolean.TRUE, PageQuery.of(2, 10));

        assertThat(page.items()).isEmpty();
        verify(store).pageStocks(null, "WH01", Boolean.TRUE, 10, 10);
    }

    @Test
    @DisplayName("库存流水：带物料编码与仓库映射")
    void movesMaps() {
        when(store.countMoves(nullable(String.class), nullable(LocalDate.class), nullable(LocalDate.class)))
                .thenReturn(1L);
        when(store.pageMoves(nullable(String.class), nullable(LocalDate.class), nullable(LocalDate.class),
                anyInt(), anyInt())).thenReturn(List.of(
                new MoveRow(9L, "CAP-0402", "贴片电容", "WH01", "GR", new BigDecimal("58.0000"),
                        "RECEIPT", 401L, LocalDateTime.of(2026, 12, 8, 14, 30, 0), "buyer")));

        PageResult<StockMoveView> page = inventoryService.moves(null, null, null, PageQuery.of(1, 20));

        assertThat(page.total()).isEqualTo(1L);
        assertThat(page.items()).singleElement().satisfies(m -> {
            assertThat(m.bizType()).isEqualTo("GR");
            assertThat(m.qty()).isEqualByComparingTo("58.0000");
            assertThat(m.refType()).isEqualTo("RECEIPT");
            assertThat(m.refId()).isEqualTo(401L);
            assertThat(m.createdBy()).isEqualTo("buyer");
        });
    }

    @Test
    @DisplayName("重建：先清空全部在库量，再按流水汇总逐行回填，返回行数与流水数")
    void rebuildZeroesThenBackfills() {
        when(store.countMoves()).thenReturn(5L);
        when(store.sumsByItemAndWarehouse()).thenReturn(List.of(
                new SumRow(1L, "WH01", new BigDecimal("58.0000")),
                new SumRow(2L, "WH01", new BigDecimal("2.0000")),
                new SumRow(1L, "WH02", new BigDecimal("7.0000"))));

        RebuildResult result = inventoryService.rebuild();

        assertThat(result.stockRows()).isEqualTo(3);
        assertThat(result.moveRows()).isEqualTo(5);
        assertThat(result.warehouses()).isEqualTo(2);
        verify(store).zeroOnHand();
        verify(store, times(3)).setOnHand(anyLong(), anyString(), any());
        verify(store).setOnHand(1L, "WH01", new BigDecimal("58.0000"));
        verify(store, never()).addOnHand(anyLong(), anyString(), any());
    }

    private StockRow stock(long id, String code, String name, String onHand, String allocated, String safety) {
        return new StockRow(id, code, name, "WH01", new BigDecimal(onHand), new BigDecimal(allocated),
                new BigDecimal(safety));
    }
}
