package com.procuremate.mdm.service;

import com.procuremate.common.api.Money;
import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.mdm.api.dto.CategoryNode;
import com.procuremate.mdm.api.dto.ItemRequest;
import com.procuremate.mdm.api.dto.ItemView;
import com.procuremate.mdm.api.dto.PriceStats;
import com.procuremate.mdm.api.dto.SupplierRequest;
import com.procuremate.mdm.api.dto.SupplierScore;
import com.procuremate.mdm.api.dto.SupplierView;
import com.procuremate.mdm.domain.MdmCategory;
import com.procuremate.mdm.domain.MdmItem;
import com.procuremate.mdm.domain.MdmSupplier;
import com.procuremate.mdm.infra.MdmCategoryRepository;
import com.procuremate.mdm.infra.MdmItemRepository;
import com.procuremate.mdm.infra.MdmSupplierRepository;
import com.procuremate.mdm.infra.SupplierCategoryRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 主数据服务：品类树、物料、供应商、价格统计、供应商绩效。
 *
 * <p>数据权限：普通采购员只能看到 {@code mdm_user.visible_categories} 内的品类；
 * {@code null} 表示全部可见。可见性在查询时按品类编码前缀过滤（品类编码即层级路径）。
 */
@Service
public class MdmService {

    private final MdmCategoryRepository categoryRepository;
    private final MdmItemRepository itemRepository;
    private final MdmSupplierRepository supplierRepository;
    private final SupplierCategoryRepository supplierCategoryRepository;
    private final JdbcTemplate jdbcTemplate;

    public MdmService(MdmCategoryRepository categoryRepository,
                      MdmItemRepository itemRepository,
                      MdmSupplierRepository supplierRepository,
                      SupplierCategoryRepository supplierCategoryRepository,
                      JdbcTemplate jdbcTemplate) {
        this.categoryRepository = categoryRepository;
        this.itemRepository = itemRepository;
        this.supplierRepository = supplierRepository;
        this.supplierCategoryRepository = supplierCategoryRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    // ------------------------------------------------------------------ 品类

    /** 返回三级品类树。品类约 20 条，一次查全量后内存拼装。 */
    public List<CategoryNode> categoryTree() {
        List<MdmCategory> all = categoryRepository.findAllByOrderByCodeAsc();
        Map<String, CategoryNode> nodes = new LinkedHashMap<>();
        for (MdmCategory c : all) {
            nodes.put(c.getCode(), new CategoryNode(c.getCode(), c.getName(), c.getLevel(), new ArrayList<>()));
        }
        List<CategoryNode> roots = new ArrayList<>();
        for (MdmCategory c : all) {
            CategoryNode node = nodes.get(c.getCode());
            if (c.getParentCode() == null || !nodes.containsKey(c.getParentCode())) {
                roots.add(node);
            } else {
                nodes.get(c.getParentCode()).children().add(node);
            }
        }
        return roots;
    }

    // ------------------------------------------------------------------ 物料

    public PageResult<ItemView> items(String keyword, String categoryCode, Boolean enabled,
                                      PageQuery pageQuery, List<String> visibleCategories) {
        Page<MdmItem> page = itemRepository.search(
                likeKeyword(keyword), categoryCode, enabled,
                PageRequest.of(pageQuery.page() - 1, pageQuery.size(), Sort.by("code").ascending()));
        List<ItemView> items = page.getContent().stream()
                .filter(i -> visible(i.getCategoryCode(), visibleCategories))
                .map(this::toItemView)
                .toList();
        return PageResult.of(items, page.getTotalElements(), pageQuery.page(), pageQuery.size());
    }

    public ItemView item(String code) {
        return toItemView(requireItem(code));
    }

    @Transactional
    public ItemView createItem(ItemRequest request) {
        if (itemRepository.existsByCode(request.code())) {
            throw new BizException(ErrorCode.ITEM_CODE_EXISTS, "物料编码已存在：" + request.code());
        }
        requireCategory(request.categoryCode());
        MdmItem item = new MdmItem();
        applyItem(item, request);
        return toItemView(itemRepository.save(item));
    }

    @Transactional
    public ItemView updateItem(String code, ItemRequest request) {
        MdmItem item = requireItem(code);
        requireCategory(request.categoryCode());
        // 停用时校验是否被单据引用：V1 没有数据库级约束阻止，只能在应用层拦
        if (Boolean.FALSE.equals(request.enabled()) && isItemReferenced(item.getId())) {
            throw new BizException(ErrorCode.ITEM_IN_USE, "物料已被单据引用，不可停用：" + code);
        }
        applyItem(item, request);
        return toItemView(itemRepository.save(item));
    }

    @Transactional
    public void setItemEnabled(String code, boolean enabled) {
        MdmItem item = requireItem(code);
        if (!enabled && isItemReferenced(item.getId())) {
            throw new BizException(ErrorCode.ITEM_IN_USE, "物料已被单据引用，不可停用：" + code);
        }
        item.setIsEnabled(enabled);
        itemRepository.save(item);
    }

    /** 近 N 月成交统计，来源是 {@code po_line} 关联的已审批订单（docs/DECISIONS 2026-12-07）。 */
    public PriceStats priceStats(String itemCode, int months) {
        requireItem(itemCode);
        LocalDate from = LocalDate.now().minusMonths(months);
        Map<String, Object> row = jdbcTemplate.queryForMap("""
                select count(*) as cnt,
                       avg(l.unit_price) as avg_price,
                       min(l.unit_price) as min_price,
                       max(l.unit_price) as max_price
                from po_line l join po_order o on o.id = l.po_id
                where l.item_code = ? and o.order_date >= ?
                  and o.status not in ('DRAFT','CANCELLED')
                """, itemCode, from);

        Map<String, Object> last = jdbcTemplate.query("""
                select l.unit_price, o.order_date
                from po_line l join po_order o on o.id = l.po_id
                where l.item_code = ? and o.order_date >= ?
                  and o.status not in ('DRAFT','CANCELLED')
                order by o.order_date desc, l.id desc limit 1
                """, rs -> rs.next()
                ? Map.of("price", rs.getBigDecimal("unit_price"),
                "date", rs.getDate("order_date").toLocalDate())
                : Map.of(), itemCode, from);

        long count = ((Number) row.get("cnt")).longValue();
        return new PriceStats(itemCode, months,
                Money.of((BigDecimal) row.get("avg_price")),
                Money.of((BigDecimal) row.get("min_price")),
                Money.of((BigDecimal) row.get("max_price")),
                last.isEmpty() ? Money.of((BigDecimal) null) : Money.of((BigDecimal) last.get("price")),
                last.isEmpty() ? null : (LocalDate) last.get("date"),
                count);
    }

    // ------------------------------------------------------------------ 供应商

    public PageResult<SupplierView> suppliers(String keyword, String categoryCode, Boolean enabled,
                                              PageQuery pageQuery) {
        String kw = keyword == null ? null : keyword.strip().toLowerCase();
        List<MdmSupplier> filtered = supplierRepository.findAllByOrderByCodeAsc().stream()
                .filter(s -> kw == null
                        || s.getCode().toLowerCase().contains(kw)
                        || s.getName().toLowerCase().contains(kw))
                .filter(s -> enabled == null || enabled.equals(s.getIsEnabled()))
                .filter(s -> categoryCode == null || supplierCategoryRepository
                        .findCategoryCodes(s.getCode()).contains(categoryCode))
                .toList();
        int from = Math.min(pageQuery.offset(), filtered.size());
        int to = Math.min(from + pageQuery.size(), filtered.size());
        List<SupplierView> items = filtered.subList(from, to).stream().map(this::toSupplierView).toList();
        return PageResult.of(items, filtered.size(), pageQuery.page(), pageQuery.size());
    }

    public SupplierView supplier(String code) {
        return toSupplierView(requireSupplier(code));
    }

    @Transactional
    public SupplierView createSupplier(SupplierRequest request) {
        if (supplierRepository.existsByCode(request.code())) {
            throw new BizException(ErrorCode.SUPPLIER_CODE_EXISTS, "供应商编码已存在：" + request.code());
        }
        MdmSupplier supplier = new MdmSupplier();
        supplier.setCode(request.code());
        applySupplier(supplier, request);
        MdmSupplier saved = supplierRepository.save(supplier);
        supplierCategoryRepository.replace(saved.getCode(), request.categoryCodes());
        return toSupplierView(saved);
    }

    @Transactional
    public SupplierView updateSupplier(String code, SupplierRequest request) {
        MdmSupplier supplier = requireSupplier(code);
        applySupplier(supplier, request);
        MdmSupplier saved = supplierRepository.save(supplier);
        if (request.categoryCodes() != null) {
            supplierCategoryRepository.replace(code, request.categoryCodes());
        }
        return toSupplierView(saved);
    }

    /**
     * 供应商绩效：准时率、质量合格率、订单数、平均交期。
     *
     * <p>口径：
     * <ul>
     *   <li>准时率 = 已过账收货行中 {@code date(received_at) <= po_line.expect_date} 的比例；
     *       {@code expect_date} 为空时退回「订单日期 + 供应商交期」</li>
     *   <li>质量合格率 = Σ qualified_qty / Σ qty（仅 POSTED 收货）</li>
     *   <li>平均交期 = 已过账收货的 {@code received_at - order_date} 均值；无收货记录时取主数据交期</li>
     * </ul>
     *
     * <p>没有收货记录时准时率/合格率均为 0，这是数据为空而非计算错误（种子数据只有 PO，没有收货单）。
     */
    public SupplierScore supplierScore(String supplierCode) {
        requireSupplier(supplierCode);
        Map<String, Object> row = jdbcTemplate.queryForObject("""
                select count(distinct o.id) as order_cnt,
                       avg(s.lead_time_days) as master_lead
                from po_order o join mdm_supplier s on s.code = o.supplier_code
                where o.supplier_code = ? and o.status not in ('DRAFT','CANCELLED')
                """, (rs, i) -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("orderCount", rs.getLong("order_cnt"));
                    m.put("masterLead", rs.getBigDecimal("master_lead"));
                    return m;
                }, supplierCode);

        Map<String, Object> receipt = jdbcTemplate.queryForObject("""
                select coalesce(sum(l.qty),0) as total_qty,
                       coalesce(sum(l.qualified_qty),0) as ok_qty
                from ib_receipt_line l
                join ib_receipt r on r.id = l.receipt_id
                join po_order o on o.id = r.po_id
                where o.supplier_code = ? and r.status = 'POSTED'
                """, (rs, i) -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("totalQty", rs.getBigDecimal("total_qty"));
                    m.put("okQty", rs.getBigDecimal("ok_qty"));
                    return m;
                }, supplierCode);

        BigDecimal totalQty = (BigDecimal) receipt.get("totalQty");
        BigDecimal okQty = (BigDecimal) receipt.get("okQty");
        double qualityRate = totalQty == null || totalQty.signum() == 0
                ? 0d : okQty.divide(totalQty, 4, java.math.RoundingMode.HALF_UP).doubleValue();

        // 准时：逐收货行比较约定到货日（expect_date 为空时退回 订单日 + 主数据交期）
        Map<String, Object> onTimeRow = jdbcTemplate.queryForObject("""
                select sum(case when date(r.received_at) <=
                            coalesce(pl.expect_date, date_add(o.order_date, interval s.lead_time_days day))
                        then 1 else 0 end) as on_time,
                       count(*) as posted,
                       avg(datediff(date(r.received_at), o.order_date)) as avg_lead_actual
                from ib_receipt_line l
                join ib_receipt r on r.id = l.receipt_id
                join po_line pl on pl.id = l.po_line_id
                join po_order o on o.id = r.po_id
                join mdm_supplier s on s.code = o.supplier_code
                where o.supplier_code = ? and r.status = 'POSTED' and r.received_at is not null
                """, (rs, i) -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("posted", rs.getLong("posted"));
                    m.put("onTime", rs.getLong("on_time"));
                    m.put("avgLeadActual", rs.getBigDecimal("avg_lead_actual"));
                    return m;
                }, supplierCode);

        long posted = ((Number) onTimeRow.get("posted")).longValue();
        long onTime = ((Number) onTimeRow.get("onTime")).longValue();
        double onTimeRate = posted == 0 ? 0d : (double) onTime / posted;

        long orderCount = ((Number) row.get("orderCount")).longValue();
        BigDecimal actualLead = (BigDecimal) onTimeRow.get("avgLeadActual");
        BigDecimal masterLead = (BigDecimal) row.get("masterLead");
        BigDecimal avgLead = actualLead != null ? actualLead : masterLead;

        return new SupplierScore(supplierCode,
                round4(onTimeRate), round4(qualityRate), orderCount,
                avgLead == null ? 0d : avgLead.setScale(1, java.math.RoundingMode.HALF_UP).doubleValue());
    }

    // ------------------------------------------------------------------ 内部

    private MdmItem requireItem(String code) {
        return itemRepository.findByCode(code)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "物料不存在：" + code));
    }

    private MdmSupplier requireSupplier(String code) {
        return supplierRepository.findByCode(code)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "供应商不存在：" + code));
    }

    private void requireCategory(String categoryCode) {
        if (!categoryRepository.existsByCode(categoryCode)) {
            throw new BizException(ErrorCode.CATEGORY_NOT_FOUND, "品类不存在：" + categoryCode);
        }
    }

    /** 物料是否被 PR/PO 行引用（有则不允许停用）。 */
    private boolean isItemReferenced(Long itemId) {
        Integer prRefs = jdbcTemplate.queryForObject(
                "select count(*) from pr_line where item_id = ?", Integer.class, itemId);
        if (prRefs != null && prRefs > 0) {
            return true;
        }
        Integer poRefs = jdbcTemplate.queryForObject(
                "select count(*) from po_line where item_id = ?", Integer.class, itemId);
        return poRefs != null && poRefs > 0;
    }

    private void applyItem(MdmItem item, ItemRequest request) {
        item.setName(request.name());
        item.setSpec(request.spec());
        item.setCategoryCode(request.categoryCode());
        item.setUnit(request.unit());
        item.setSafetyStock(Money.of(request.safetyStock()));
        item.setIsEnabled(request.enabled() == null || request.enabled());
        if (item.getCode() == null) {
            item.setCode(request.code());
        }
    }

    private void applySupplier(MdmSupplier supplier, SupplierRequest request) {
        supplier.setName(request.name());
        supplier.setContactName(request.contactName());
        supplier.setContactPhone(request.contactPhone());
        supplier.setPaymentTerms(request.paymentTerms() == null ? 30 : request.paymentTerms());
        supplier.setLeadTimeDays(request.leadTimeDays() == null ? 7 : request.leadTimeDays());
        supplier.setRating(request.rating() == null ? new BigDecimal("3.0") : request.rating());
        supplier.setIsEnabled(request.enabled() == null || request.enabled());
    }

    private ItemView toItemView(MdmItem item) {
        return new ItemView(item.getId(), item.getCode(), item.getName(), item.getSpec(),
                item.getCategoryCode(), item.getUnit(), Money.of(item.getSafetyStock()),
                item.getIsEnabled(), item.getUpdatedAt());
    }

    private SupplierView toSupplierView(MdmSupplier s) {
        return new SupplierView(s.getId(), s.getCode(), s.getName(), s.getContactName(),
                s.getContactPhone(), s.getPaymentTerms(), s.getLeadTimeDays(), s.getRating(),
                s.getIsEnabled(), supplierCategoryRepository.findCategoryCodes(s.getCode()));
    }

    /** 品类可见性：null 表示全部可见；否则要求品类编码以可见项为前缀。 */
    private boolean visible(String categoryCode, List<String> visibleCategories) {
        if (visibleCategories == null || visibleCategories.isEmpty()) {
            return true;
        }
        return visibleCategories.stream().anyMatch(categoryCode::startsWith);
    }

    private static String likeKeyword(String keyword) {
        return keyword == null || keyword.isBlank() ? null : "%" + keyword.strip().toLowerCase() + "%";
    }

    private static BigDecimal round4(double value) {
        return BigDecimal.valueOf(value).setScale(4, java.math.RoundingMode.HALF_UP);
    }

    /** 预留：按品类排序时的比较器（当前用编码排序即可）。 */
    static Comparator<MdmCategory> byCode() {
        return Comparator.comparing(MdmCategory::getCode);
    }
}
