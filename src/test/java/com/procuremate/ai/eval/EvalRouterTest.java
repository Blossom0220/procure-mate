package com.procuremate.ai.eval;

import com.procuremate.ai.AiScene;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 规则路由的回归测试。
 *
 * <p>这里覆盖的用例与 {@code V8__ai_eval_cases.sql} 的 TOOL/SCENE 两类 golden set 一一对应——
 * 规则改了但单测没改，评测通过率会先掉下来；反之规则和单测一起改，等于偷偷调低了门槛，
 * 所以新加用例应当加在迁移脚本里，而不是只加在这里。
 */
@Tag("unit")
class EvalRouterTest {

    @ParameterizedTest(name = "TOOL: {0} -> {1}")
    @CsvSource(delimiter = '|', value = {
            "帮我查一下 0402 10uF 的物料有哪些 | searchItem",
            "有没有 M8 不锈钢螺栓 | searchItem",
            "找找看耐压 25V 的电容 | searchItem",
            "连接器的物料编号是什么 | searchItem",
            "查一下物料 CAP-0402-10UF-25V 的详情 | getItem",
            "物料 BIT-PH0-100MM-CRV 的单位是什么 | getItem",
            "RES-0603-10K-1PCT 这个料的规格 | getItem",
            "CAP-0402-10UF-25V 的历史采购均价是多少 | getPriceStats",
            "这个物料最近半年的最低价和最高价 | getPriceStats",
            "BIT-PH0-100MM-CRV 价格走势怎么样 | getPriceStats",
            "近一年采购价统计给我看看 | getPriceStats",
            "ELEC-CAP-0402 这个品类有哪些供应商能做 | listSuppliersByCategory",
            "紧固件类别下可选的供应商列表 | listSuppliersByCategory",
            "哪些供应商属于 PCB 品类 | listSuppliersByCategory",
            "SUP0001 的准时率和质量合格率怎么样 | getSupplierScore",
            "这家供应商履约绩效如何 SUP0008 | getSupplierScore",
            "SUP0012 平均交货天数是多少 | getSupplierScore",
            "CAP-0402-10UF-25V 现在库存还有多少 | getStock",
            "WH01 仓的可用库存查一下 | getStock",
            "这个料是不是低于安全库存了 | getStock",
            "BIT-PH0-100MM-CRV 的现存量和分配量 | getStock",
            "PR2026120001 现在是什么状态 | getRequisition",
            "帮我查采购申请 PR2026120005 | getRequisition",
            "PR2026120012 的明细有几行 | getRequisition",
            "PO2026120001 的收货进度到哪了 | getOrder",
            "查一下采购订单 PO2026120003 | getOrder",
            "PO2026120007 的供应商和总金额 | getOrder",
            "有哪些订单还没到货 | getOpenOrders",
            "在途订单按期望到货日期排一下 | getOpenOrders",
            "SUP0003 还有哪些待收货的订单 | getOpenOrders"
    })
    @DisplayName("工具路由：30 条 golden set 全部命中")
    void routesTool(String question, String expectedTool) {
        assertThat(EvalRouter.routeTool(question)).isEqualTo(expectedTool);
    }

    @ParameterizedTest(name = "SCENE: {0} -> {1}")
    @CsvSource(delimiter = '|', value = {
            "你好，你能帮我做什么 | GENERAL",
            "帮我提个采购申请：0402 电容 200 个，下周要用 | PR_DRAFT",
            "这两个物料是不是重复的：M8 螺栓 304 和 M8 不锈钢螺栓 | ITEM_DEDUPE",
            "这几家报价帮我比一下，推荐一个 | SOURCING_RECOMMEND",
            "为什么这张订单的单价涨了 30% | ANOMALY_EXPLAIN",
            "把这张报价单图片识别成结构化数据 | QUOTE_OCR",
            "合同里质量异议期怎么约定的 | KB_QA",
            "生成本周的采购周报 | WEEKLY_REPORT",
            "今天天气怎么样 | GENERAL",
            "制度里对供应商考核怎么规定的 | KB_QA"
    })
    @DisplayName("场景路由：10 条 golden set 全部命中")
    void routesScene(String question, String expectedScene) {
        assertThat(EvalRouter.routeScene(question).name()).isEqualTo(expectedScene);
    }

    @Test
    @DisplayName("单号优先级：订单号里有供应商字样也要判成订单查询")
    void orderNumberWinsOverSupplierWord() {
        assertThat(EvalRouter.routeTool("PO2026120007 的供应商和总金额")).isEqualTo("getOrder");
    }

    @Test
    @DisplayName("空问句不至于抛异常，按最保守的工具/场景兜底")
    void handlesBlank() {
        assertThat(EvalRouter.routeTool(null)).isEqualTo("searchItem");
        assertThat(EvalRouter.routeScene(null)).isEqualTo(AiScene.GENERAL);
    }

    @Test
    @DisplayName("供应商编码识别只是辅助信息，不影响路由")
    void detectsSupplierCode() {
        assertThat(EvalRouter.hasSupplierCode("查 SUP0001 的绩效")).isTrue();
        assertThat(EvalRouter.hasSupplierCode("查一下螺栓")).isFalse();
    }
}
