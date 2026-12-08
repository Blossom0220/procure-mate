package com.procuremate.inbound.infra;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 库存读写（{@code iv_stock} / {@code iv_stock_move}）。
 *
 * <p>这两张表没有 version / 审计列，用实体反而要绕开基类；且库存是"可由流水重算"的派生数据，
 * 读写都只是一条 SQL，JdbcTemplate 比 JPA 更直接：
 * <ul>
 *   <li>过账时 {@code on_hand += qualified_qty}，靠唯一键 {@code uk_stock(item_id, warehouse_code)}
 *       做原子 upsert，避免"先查再写"的竞态；</li>
 *   <li>查询走 join {@code mdm_item} 取名称与安全库存，安全库存比较在 SQL 里做，
 *       分页总数才准。</li>
 * </ul>
 */
@Component
public class StockStore {

    private static final String STOCK_SELECT = """
            select s.id, i.code as item_code, i.name as item_name, s.warehouse_code,
                   s.on_hand, s.allocated, i.safety_stock
            from iv_stock s
            join mdm_item i on i.id = s.item_id
            where (:itemCode is null or i.code = :itemCode)
              and (:warehouseCode is null or s.warehouse_code = :warehouseCode)
              and (:belowSafety is null
                   or (:belowSafety = 1 and s.on_hand < i.safety_stock))
            """;

    private static final String MOVE_SELECT = """
            select m.id, i.code as item_code, i.name as item_name, m.warehouse_code,
                   m.biz_type, m.qty, m.ref_type, m.ref_id, m.occurred_at, m.created_by
            from iv_stock_move m
            join mdm_item i on i.id = m.item_id
            where (:itemCode is null or i.code = :itemCode)
              and (:from is null or m.occurred_at >= :from)
              and (:to is null or m.occurred_at < :to)
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public StockStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<StockRow> pageStocks(String itemCode, String warehouseCode, Boolean onlyBelowSafety,
                                     int offset, int size) {
        MapSqlParameterSource params = stockParams(itemCode, warehouseCode, onlyBelowSafety)
                .addValue("size", size)
                .addValue("offset", offset);
        return jdbc.query(STOCK_SELECT + " order by i.code, s.warehouse_code limit :size offset :offset", params,
                (rs, rowNum) -> new StockRow(
                        rs.getLong("id"),
                        rs.getString("item_code"),
                        rs.getString("item_name"),
                        rs.getString("warehouse_code"),
                        rs.getBigDecimal("on_hand"),
                        rs.getBigDecimal("allocated"),
                        rs.getBigDecimal("safety_stock")));
    }

    public long countStocks(String itemCode, String warehouseCode, Boolean onlyBelowSafety) {
        Long total = jdbc.queryForObject("select count(*) from (" + STOCK_SELECT + ") t",
                stockParams(itemCode, warehouseCode, onlyBelowSafety), Long.class);
        return total == null ? 0L : total;
    }

    private MapSqlParameterSource stockParams(String itemCode, String warehouseCode, Boolean onlyBelowSafety) {
        return new MapSqlParameterSource()
                .addValue("itemCode", blankToNull(itemCode))
                .addValue("warehouseCode", blankToNull(warehouseCode))
                .addValue("belowSafety", Boolean.TRUE.equals(onlyBelowSafety) ? 1 : null);
    }

    public List<MoveRow> pageMoves(String itemCode, LocalDate from, LocalDate to, int offset, int size) {
        MapSqlParameterSource params = moveParams(itemCode, from, to)
                .addValue("size", size)
                .addValue("offset", offset);
        return jdbc.query(MOVE_SELECT + " order by m.occurred_at desc, m.id desc limit :size offset :offset", params,
                (rs, rowNum) -> new MoveRow(
                        rs.getLong("id"),
                        rs.getString("item_code"),
                        rs.getString("item_name"),
                        rs.getString("warehouse_code"),
                        rs.getString("biz_type"),
                        rs.getBigDecimal("qty"),
                        rs.getString("ref_type"),
                        (Long) rs.getObject("ref_id"),
                        rs.getObject("occurred_at", LocalDateTime.class),
                        rs.getString("created_by")));
    }

    public long countMoves(String itemCode, LocalDate from, LocalDate to) {
        Long total = jdbc.queryForObject("select count(*) from (" + MOVE_SELECT + ") t",
                moveParams(itemCode, from, to), Long.class);
        return total == null ? 0L : total;
    }

    private MapSqlParameterSource moveParams(String itemCode, LocalDate from, LocalDate to) {
        return new MapSqlParameterSource()
                .addValue("itemCode", blankToNull(itemCode))
                .addValue("from", from == null ? null : from.atStartOfDay())
                .addValue("to", to == null ? null : to.plusDays(1).atStartOfDay());
    }

    /** 入库累加：唯一键冲突即叠加，不发 select。数量为 0 时也要建出余额行。 */
    public void addOnHand(long itemId, String warehouseCode, BigDecimal delta) {
        jdbc.update("""
                insert into iv_stock (item_id, warehouse_code, on_hand, allocated)
                values (:itemId, :warehouseCode, :delta, 0)
                on duplicate key update on_hand = on_hand + values(on_hand)
                """, new MapSqlParameterSource()
                .addValue("itemId", itemId)
                .addValue("warehouseCode", warehouseCode)
                .addValue("delta", delta));
    }

    public void insertMove(long itemId, String warehouseCode, String bizType, BigDecimal qty,
                           String refType, Long refId, String createdBy) {
        jdbc.update("""
                insert into iv_stock_move (item_id, warehouse_code, biz_type, qty, ref_type, ref_id, created_by)
                values (:itemId, :warehouseCode, :bizType, :qty, :refType, :refId, :createdBy)
                """, new MapSqlParameterSource()
                .addValue("itemId", itemId)
                .addValue("warehouseCode", warehouseCode)
                .addValue("bizType", bizType)
                .addValue("qty", qty)
                .addValue("refType", refType)
                .addValue("refId", refId)
                .addValue("createdBy", createdBy));
    }

    /** 按 (物料, 仓库) 聚合流水，重建库存用。 */
    public List<SumRow> sumsByItemAndWarehouse() {
        return jdbc.query("""
                select item_id, warehouse_code, sum(qty) as qty
                from iv_stock_move
                group by item_id, warehouse_code
                """, new MapSqlParameterSource(), (rs, rowNum) -> new SumRow(
                rs.getLong("item_id"),
                rs.getString("warehouse_code"),
                rs.getBigDecimal("qty")));
    }

    public int zeroOnHand() {
        return jdbc.update("update iv_stock set on_hand = 0", new MapSqlParameterSource());
    }

    /** 余额行存在则覆盖 on_hand，否则插入；保留了 allocated（在途占用不随重算变化）。 */
    public int setOnHand(long itemId, String warehouseCode, BigDecimal onHand) {
        int updated = jdbc.update("""
                update iv_stock set on_hand = :onHand
                where item_id = :itemId and warehouse_code = :warehouseCode
                """, new MapSqlParameterSource()
                .addValue("itemId", itemId)
                .addValue("warehouseCode", warehouseCode)
                .addValue("onHand", onHand));
        if (updated == 0) {
            jdbc.update("""
                    insert into iv_stock (item_id, warehouse_code, on_hand, allocated)
                    values (:itemId, :warehouseCode, :onHand, 0)
                    """, new MapSqlParameterSource()
                    .addValue("itemId", itemId)
                    .addValue("warehouseCode", warehouseCode)
                    .addValue("onHand", onHand));
        }
        return updated;
    }

    public long countMoves() {
        Long total = jdbc.queryForObject("select count(*) from iv_stock_move", new MapSqlParameterSource(), Long.class);
        return total == null ? 0L : total;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    public record StockRow(long id, String itemCode, String itemName, String warehouseCode,
                           BigDecimal onHand, BigDecimal allocated, BigDecimal safetyStock) {
    }

    public record MoveRow(long id, String itemCode, String itemName, String warehouseCode, String bizType,
                          BigDecimal qty, String refType, Long refId, LocalDateTime occurredAt, String createdBy) {
    }

    public record SumRow(long itemId, String warehouseCode, BigDecimal qty) {
    }
}
