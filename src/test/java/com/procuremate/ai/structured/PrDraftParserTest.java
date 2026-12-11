package com.procuremate.ai.structured;

import com.procuremate.ai.structured.PrDraftParser.CatalogItem;
import com.procuremate.ai.structured.PrDraftParser.Parsed;
import com.procuremate.ai.structured.PrDraftParser.ParsedLine;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 规则解析器单测（T3.1 的降级路径）。
 *
 * <p>测试目录刻意用小而全的样本：真实主数据 200 条里大量同规格不同封装，
 * 断言"唯一命中"时必须让目录本身足以区分（0402/0603、10UF/100NF、25V/16V）。
 * 用真库做断言会让这个单测从"验证匹配算法"退化成"验证 V2 造数内容"。
 */
@Tag("unit")
class PrDraftParserTest {

    /** 固定基准日：所有"月底"断言都靠它，避免随跑测日期漂移。 */
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 11);

    private static List<CatalogItem> catalog() {
        return List.of(
                new CatalogItem("CAP-0402-10UF-25V", "贴片电容 0402 10UF 25V X5R",
                        "容值10UF 耐压25V 介质X5R 精度±10% 封装0402", "PCS"),
                new CatalogItem("CAP-0402-10UF-16V", "贴片电容 0402 10UF 16V X5R",
                        "容值10UF 耐压16V 介质X5R 精度±10% 封装0402", "PCS"),
                new CatalogItem("CAP-0402-100NF-25V", "贴片电容 0402 100NF 25V X5R",
                        "容值100NF 耐压25V 介质X5R 精度±10% 封装0402", "PCS"),
                new CatalogItem("CAP-0603-10UF-25V", "贴片电容 0603 10UF 25V X5R",
                        "容值10UF 耐压25V 介质X5R 精度±10% 封装0603", "PCS"),
                new CatalogItem("RES-0402-10K-1PCT", "贴片电阻 0402 10K 1%",
                        "阻值10K 精度1% 封装0402", "PCS"),
                new CatalogItem("BIT-PH0-100MM-CRV", "十字螺丝刀批头 PH0 100MM",
                        "规格PH0 长度100MM 材质CRV", "PCS"));
    }

    @Test
    @DisplayName("规格齐全时唯一命中：0402 + 10UF + 25V")
    void parsesUniqueItem() {
        Parsed parsed = PrDraftParser.parse("采购 D04 200个 0402 10uF 25V 电容，月底前到", catalog(), TODAY);

        assertThat(parsed.deptCode()).isEqualTo("D04");
        assertThat(parsed.expectDate()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(parsed.lines()).hasSize(1);
        ParsedLine line = parsed.lines().get(0);
        assertThat(line.itemCode()).isEqualTo("CAP-0402-10UF-25V");
        assertThat(line.itemName()).isEqualTo("贴片电容 0402 10UF 25V X5R");
        assertThat(line.qty()).isEqualTo("200");
        // 单位取主数据，不取句子里的"个"——主数据才是权威口径
        assertThat(line.unit()).isEqualTo("PCS");
        assertThat(line.confidence()).isNotNull().isGreaterThan(0.8d);
        assertThat(parsed.needMoreInfo()).isEmpty();
    }

    @Test
    @DisplayName("缺关键规格时不猜编码，返回候选让人挑")
    void asksForChoiceWhenAmbiguous() {
        Parsed parsed = PrDraftParser.parse("下个月A线要换200个0402封装10uF电容", catalog(), TODAY);

        assertThat(parsed.lines()).hasSize(1);
        assertThat(parsed.lines().get(0).itemCode()).isNull();
        assertThat(parsed.lines().get(0).qty()).isEqualTo("200");
        assertThat(parsed.needMoreInfo()).hasSize(1);
        assertThat(parsed.needMoreInfo().get(0)).contains("候选").contains("CAP-0402-10UF-25V");
    }

    @Test
    @DisplayName("中文数量：两百 → 200")
    void parsesChineseQuantity() {
        Parsed parsed = PrDraftParser.parse("需要两百个 0402 100NF 25V 电容", catalog(), TODAY);

        assertThat(parsed.lines().get(0).qty()).isEqualTo("200");
        assertThat(parsed.lines().get(0).itemCode()).isEqualTo("CAP-0402-100NF-25V");
    }

    @Test
    @DisplayName("多物料：用「和」切分，各自带自己的数量")
    void parsesMultipleLines() {
        Parsed parsed = PrDraftParser.parse(
                "200个 0402 10UF 25V 电容 和 500个 0402 100NF 25V 电容", catalog(), TODAY);

        assertThat(parsed.lines()).hasSize(2);
        assertThat(parsed.lines().get(0).itemCode()).isEqualTo("CAP-0402-10UF-25V");
        assertThat(parsed.lines().get(0).qty()).isEqualTo("200");
        assertThat(parsed.lines().get(1).itemCode()).isEqualTo("CAP-0402-100NF-25V");
        assertThat(parsed.lines().get(1).qty()).isEqualTo("500");
    }

    @Test
    @DisplayName("原话里写了物料编码时精确命中，置信度最高")
    void parsesExplicitItemCode() {
        Parsed parsed = PrDraftParser.parse("帮我把 CAP-0402-10UF-25V 报 50 个", catalog(), TODAY);

        assertThat(parsed.lines()).hasSize(1);
        assertThat(parsed.lines().get(0).itemCode()).isEqualTo("CAP-0402-10UF-25V");
        assertThat(parsed.lines().get(0).qty()).isEqualTo("50");
        assertThat(parsed.lines().get(0).confidence()).isEqualTo(0.99d);
    }

    @Test
    @DisplayName("只有泛称没有规格：不硬凑，要求手动填写")
    void reportsUnmatchedItem() {
        Parsed parsed = PrDraftParser.parse("买点电容和电阻", catalog(), TODAY);

        assertThat(parsed.lines()).hasSize(1);
        assertThat(parsed.lines().get(0).itemCode()).isNull();
        assertThat(parsed.needMoreInfo()).isNotEmpty();
        assertThat(parsed.needMoreInfo().get(0)).contains("未能识别");
    }

    @Test
    @DisplayName("跨年日期：12 月说「1 月 5 日」应落到明年")
    void rollsDateToNextYear() {
        assertThat(PrDraftParser.date("1月5日到货", TODAY)).isEqualTo(LocalDate.of(2027, 1, 5));
        assertThat(PrDraftParser.date("2027-01-15 前到", TODAY)).isEqualTo(LocalDate.of(2027, 1, 15));
        assertThat(PrDraftParser.date("2027/1/15", TODAY)).isEqualTo(LocalDate.of(2027, 1, 15));
    }

    @Test
    @DisplayName("「下个月月底」跨月不跨年")
    void parsesNextMonthEnd() {
        assertThat(PrDraftParser.date("下个月月底前到", TODAY)).isEqualTo(LocalDate.of(2027, 1, 31));
        assertThat(PrDraftParser.date("本月底前", TODAY)).isEqualTo(LocalDate.of(2026, 12, 31));
    }

    @Test
    @DisplayName("中文数字转换覆盖 十/百/千 与「两」")
    void convertsChineseNumbers() {
        assertThat(PrDraftParser.chineseToNumber("十")).isEqualTo(10);
        assertThat(PrDraftParser.chineseToNumber("二十")).isEqualTo(20);
        assertThat(PrDraftParser.chineseToNumber("两百")).isEqualTo(200);
        assertThat(PrDraftParser.chineseToNumber("三百五十")).isEqualTo(350);
        // "一千二"这种口语省略（=1200）不做支持：规则层不猜，留给模型路径
        assertThat(PrDraftParser.chineseToNumber("两千")).isEqualTo(2000);
    }

    @Test
    @DisplayName("标点切分子句：逗号分隔的两条需求各成一行")
    void splitsByPunctuation() {
        Parsed parsed = PrDraftParser.parse(
                "0402 10UF 25V 电容 300个；0402 10K 1% 电阻 100个", catalog(), TODAY);

        assertThat(parsed.lines()).hasSize(2);
        assertThat(parsed.lines().get(0).qty()).isEqualTo("300");
        assertThat(parsed.lines().get(1).qty()).isEqualTo("100");
        assertThat(parsed.lines().get(1).itemCode()).isEqualTo("RES-0402-10K-1PCT");
    }

    @Test
    @DisplayName("空目录时只能靠编码命中，其余一律要求手填")
    void degradesGracefullyWithoutCatalog() {
        Parsed parsed = PrDraftParser.parse("买个电容", List.of(), TODAY);

        assertThat(parsed.lines()).hasSize(1);
        assertThat(parsed.lines().get(0).itemCode()).isNull();
        assertThat(parsed.needMoreInfo()).isNotEmpty();
    }

    @Test
    @DisplayName("数量写在句末时归属到前一条需求，不额外产生空行")
    void drawsQuantityBackToPreviousClause() {
        Parsed parsed = PrDraftParser.parse("0402 10UF 25V 电容，需要 80 个", catalog(), TODAY);

        assertThat(parsed.lines()).hasSize(1);
        assertThat(parsed.lines().get(0).itemCode()).isEqualTo("CAP-0402-10UF-25V");
        assertThat(parsed.lines().get(0).qty()).isEqualTo("80");
        assertThat(parsed.needMoreInfo()).isEmpty();
    }

    @Test
    @DisplayName("交期单独成句时不产生空行，日期仍被识别")
    void doesNotTreatDateClauseAsLine() {
        Parsed parsed = PrDraftParser.parse(
                "2027-01-15 前到，采购 0402 100NF 25V 电容 150 个", catalog(), TODAY);

        assertThat(parsed.expectDate()).isEqualTo(LocalDate.of(2027, 1, 15));
        assertThat(parsed.lines()).hasSize(1);
        assertThat(parsed.lines().get(0).itemCode()).isEqualTo("CAP-0402-100NF-25V");
        assertThat(parsed.lines().get(0).qty()).isEqualTo("150");
        assertThat(parsed.needMoreInfo()).isEmpty();
    }
}
