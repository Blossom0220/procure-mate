package com.procuremate.inbound.service;

import com.procuremate.common.api.Money;
import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.inbound.api.dto.RebuildResult;
import com.procuremate.inbound.api.dto.StockMoveView;
import com.procuremate.inbound.api.dto.StockView;
import com.procuremate.inbound.infra.StockStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 库存查询与重建（docs/03 3.8）。
 *
 * <p>库存余额是派生数据：唯一事实来源是 {@code iv_stock_move}。因此所有余额都能由流水重算，
 * {@code rebuild} 就是"清零 + 按 (物料, 仓库) 求和回填"——出问题时可以在线自愈，
 * 不需要人工改库。{@code allocated} 是业务占用，不随重算变化，保留原值。
 */
@Service
public class InventoryService {

    private final StockStore stockStore;

    public InventoryService(StockStore stockStore) {
        this.stockStore = stockStore;
    }

    @Transactional(readOnly = true)
    public PageResult<StockView> stocks(String itemCode, String warehouseCode, Boolean onlyBelowSafety,
                                        PageQuery query) {
        String code = itemCode == null ? null : itemCode.trim();
        String warehouse = warehouseCode == null ? null : warehouseCode.trim();
        long total = stockStore.countStocks(code, warehouse, onlyBelowSafety);
        List<StockView> items = new ArrayList<>();
        for (StockStore.StockRow row : stockStore.pageStocks(code, warehouse, onlyBelowSafety,
                query.offset(), query.size())) {
            BigDecimal onHand = Money.of(row.onHand());
            BigDecimal allocated = Money.of(row.allocated());
            BigDecimal safetyStock = Money.of(row.safetyStock());
            items.add(new StockView(row.itemCode(), row.itemName(), row.warehouseCode(),
                    onHand, allocated, Money.sum(onHand, allocated.negate()), safetyStock,
                    onHand.compareTo(safetyStock) < 0));
        }
        return PageResult.of(items, total, query.page(), query.size());
    }

    @Transactional(readOnly = true)
    public PageResult<StockMoveView> moves(String itemCode, LocalDate from, LocalDate to, PageQuery query) {
        String code = itemCode == null ? null : itemCode.trim();
        long total = stockStore.countMoves(code, from, to);
        List<StockMoveView> items = stockStore.pageMoves(code, from, to, query.offset(), query.size()).stream()
                .map(row -> new StockMoveView(row.id(), row.itemCode(), row.itemName(), row.warehouseCode(),
                        row.bizType(), Money.of(row.qty()), row.refType(), row.refId(), row.occurredAt(),
                        row.createdBy()))
                .toList();
        return PageResult.of(items, total, query.page(), query.size());
    }

    @Transactional
    public RebuildResult rebuild() {
        long moveRows = stockStore.countMoves();
        List<StockStore.SumRow> sums = stockStore.sumsByItemAndWarehouse();
        stockStore.zeroOnHand();
        Set<String> warehouses = new HashSet<>();
        for (StockStore.SumRow sum : sums) {
            stockStore.setOnHand(sum.itemId(), sum.warehouseCode(), Money.of(sum.qty()));
            warehouses.add(sum.warehouseCode());
        }
        return new RebuildResult(sums.size(), (int) moveRows, warehouses.size());
    }
}
