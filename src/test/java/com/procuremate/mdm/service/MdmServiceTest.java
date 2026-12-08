package com.procuremate.mdm.service;

import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.mdm.api.dto.CategoryNode;
import com.procuremate.mdm.api.dto.ItemRequest;
import com.procuremate.mdm.api.dto.ItemView;
import com.procuremate.mdm.api.dto.SupplierRequest;
import com.procuremate.mdm.domain.MdmCategory;
import com.procuremate.mdm.domain.MdmItem;
import com.procuremate.mdm.domain.MdmSupplier;
import com.procuremate.mdm.infra.MdmCategoryRepository;
import com.procuremate.mdm.infra.MdmItemRepository;
import com.procuremate.mdm.infra.MdmSupplierRepository;
import com.procuremate.mdm.infra.SupplierCategoryRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 主数据服务单测：错误码 20001–20004 各一条，加品类树装配与分页上限。
 *
 * <p>不打数据库：Repository 与 JdbcTemplate 全部 mock，只验证服务层分支与错误码映射。
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class MdmServiceTest {

    @Mock
    private MdmItemRepository itemRepository;
    @Mock
    private MdmSupplierRepository supplierRepository;
    @Mock
    private MdmCategoryRepository categoryRepository;
    @Mock
    private SupplierCategoryRepository supplierCategoryRepository;
    @Mock
    private JdbcTemplate jdbcTemplate;

    @InjectMocks
    private MdmService service;

    private static MdmCategory category(String code, String name, String parent, int level) {
        MdmCategory c = new MdmCategory();
        c.setCode(code);
        c.setName(name);
        c.setParentCode(parent);
        c.setLevel(level);
        return c;
    }

    private static MdmItem item(String code, String categoryCode) {
        MdmItem i = new MdmItem();
        i.setCode(code);
        i.setName("物料" + code);
        i.setCategoryCode(categoryCode);
        i.setUnit("PCS");
        i.setSafetyStock(new BigDecimal("0.0000"));
        i.setIsEnabled(true);
        return i;
    }

    // ---------------------------------------------------------------- 品类树

    @Test
    void categoryTreeAssemblesThreeLevels() {
        when(categoryRepository.findAllByOrderByCodeAsc()).thenReturn(List.of(
                category("ELEC", "电子", null, 1),
                category("ELEC-PAS", "无源", "ELEC", 2),
                category("ELEC-PAS-CAP", "电容", "ELEC-PAS", 3),
                category("PACK", "包装", null, 1)));

        List<CategoryNode> tree = service.categoryTree();

        assertThat(tree).extracting(CategoryNode::code).containsExactly("ELEC", "PACK");
        CategoryNode elec = tree.get(0);
        assertThat(elec.children()).extracting(CategoryNode::code).containsExactly("ELEC-PAS");
        assertThat(elec.children().get(0).children())
                .extracting(CategoryNode::code).containsExactly("ELEC-PAS-CAP");
        // 叶子节点 children 为空数组而非 null，前端可直接遍历
        assertThat(elec.children().get(0).children().get(0).children()).isNotNull().isEmpty();
        assertThat(tree.get(1).children()).isEmpty();
    }

    // ---------------------------------------------------------------- 20001

    @Test
    void createItemWithExistingCodeThrows20001() {
        when(itemRepository.existsByCode("DUP")).thenReturn(true);

        assertThatThrownBy(() -> service.createItem(new ItemRequest(
                "DUP", "名称", "规格", "ELEC-PAS-CAP", "PCS", BigDecimal.ONE, true)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.ITEM_CODE_EXISTS);
    }

    // ---------------------------------------------------------------- 20002

    @Test
    void setItemEnabledRejectsReferencedItemWith20002() {
        MdmItem existing = item("USED", "ELEC-PAS-CAP");
        existing.setId(9L);
        when(itemRepository.findByCode("USED")).thenReturn(Optional.of(existing));
        when(jdbcTemplate.queryForObject(
                eq("select count(*) from pr_line where item_id = ?"), eq(Integer.class), eq(9L)))
                .thenReturn(3);

        assertThatThrownBy(() -> service.setItemEnabled("USED", false))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.ITEM_IN_USE);
    }

    // ---------------------------------------------------------------- 20003

    @Test
    void createItemWithUnknownCategoryThrows20003() {
        when(itemRepository.existsByCode("NEW")).thenReturn(false);
        when(categoryRepository.existsByCode("NO-SUCH")).thenReturn(false);

        assertThatThrownBy(() -> service.createItem(new ItemRequest(
                "NEW", "名称", "规格", "NO-SUCH", "PCS", BigDecimal.ONE, true)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.CATEGORY_NOT_FOUND);
    }

    // ---------------------------------------------------------------- 20004

    @Test
    void createSupplierWithExistingCodeThrows20004() {
        when(supplierRepository.existsByCode("DUP")).thenReturn(true);

        assertThatThrownBy(() -> service.createSupplier(new SupplierRequest(
                "DUP", "供应商", "张三", "13800000000", 30, 7, BigDecimal.ONE, true, List.of("ELEC"))))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.SUPPLIER_CODE_EXISTS);
    }

    // ---------------------------------------------------------------- 分页与数据权限

    @Test
    void itemsPageSizeIsClampedToHundred() {
        when(itemRepository.search(any(), any(), any(), any()))
                .thenReturn(org.springframework.data.domain.Page.empty());

        PageResult<ItemView> result = service.items(null, null, null, PageQuery.of(1, 5000), null);

        // PageQuery.of 已把 5000 夹到 100
        assertThat(result.size()).isEqualTo(100);
        assertThat(result.total()).isZero();
    }

    @Test
    void itemsAreHiddenWhenCategoryNotVisible() {
        MdmItem visible = item("VISIBLE", "ELEC-PAS-CAP");
        MdmItem hidden = item("HIDDEN", "PACK-CARTON-BOX");
        org.springframework.data.domain.Page<MdmItem> page =
                new org.springframework.data.domain.PageImpl<>(List.of(visible, hidden));
        when(itemRepository.search(any(), any(), any(), any())).thenReturn(page);

        PageResult<ItemView> result = service.items(null, null, null, PageQuery.of(1, 20),
                List.of("ELEC"));

        assertThat(result.items()).extracting(ItemView::code).containsExactly("VISIBLE");
    }

    @Test
    void supplierWithoutReceiptsReportsZeroRates() {
        MdmSupplier supplier = new MdmSupplier();
        supplier.setCode("SUP0001");
        supplier.setLeadTimeDays(9);
        when(supplierRepository.findByCode("SUP0001")).thenReturn(Optional.of(supplier));

        // 订单数 1、主数据交期 9；无收货记录 → posted=0、on_time=0、avg_lead_actual=null
        when(jdbcTemplate.queryForObject(anyString(), any(org.springframework.jdbc.core.RowMapper.class),
                eq("SUP0001"))).thenAnswer(inv -> {
            org.springframework.jdbc.core.RowMapper<?> mapper = inv.getArgument(1);
            String sql = inv.getArgument(0);
            java.sql.ResultSet rs = org.mockito.Mockito.mock(java.sql.ResultSet.class);
            if (sql.contains("po_order o join mdm_supplier")) {
                lenient().when(rs.getLong("order_cnt")).thenReturn(1L);
                lenient().when(rs.getBigDecimal("master_lead")).thenReturn(new BigDecimal("9"));
            } else if (sql.contains("coalesce(sum(l.qty)")) {
                lenient().when(rs.getBigDecimal("total_qty")).thenReturn(BigDecimal.ZERO);
                lenient().when(rs.getBigDecimal("ok_qty")).thenReturn(BigDecimal.ZERO);
            } else {
                lenient().when(rs.getLong("posted")).thenReturn(0L);
                lenient().when(rs.getLong("on_time")).thenReturn(0L);
                lenient().when(rs.getBigDecimal("avg_lead_actual")).thenReturn(null);
            }
            return mapper.mapRow(rs, 0);
        });

        var score = service.supplierScore("SUP0001");

        assertThat(score.orderCount()).isEqualTo(1);
        assertThat(score.onTimeRate()).isEqualByComparingTo("0.0000");
        assertThat(score.qualityRate()).isEqualByComparingTo("0.0000");
        // 无实际收货时退回主数据交期
        assertThat(score.avgLeadTimeDays()).isEqualTo(9.0);
    }
}
