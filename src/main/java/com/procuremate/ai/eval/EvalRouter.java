package com.procuremate.ai.eval;

import com.procuremate.ai.AiScene;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 评测用的**确定性路由器**：把一句中文问句映射到"该用哪个工具 / 该进哪个场景"。
 *
 * <p>为什么要有这个东西：golden set 里 TOOL/SCENE 两类用例本来是想验证"模型选得对不对"，
 * 但没有 {@code AI_API_KEY} 时模型根本调不通，整批评测就永远是"跳过"。于是把它拆成两层：
 * <ol>
 *   <li><b>规则层</b>（本类）：先给出一条基线的工具/场景识别率。规则能答对多少，
 *       模型的增量就一目了然；规则答不对的用例，说明问句本身含糊，值得回看提示词。</li>
 *   <li><b>模型层</b>：接入真实 Key 后再跑同一批用例比增量（{@code STRUCT} 类就是这么设计的）。</li>
 * </ol>
 *
 * <p>规则顺序即优先级，改动顺序会直接影响通过率——例如 PO 单号必须排在"供应商"之前，
 * 否则"PO2026120007 的供应商和总金额"会被判成供应商查询。
 */
public final class EvalRouter {

    // 注意：normalize() 会把问句转成小写，所以所有编码正则都必须带 CASE_INSENSITIVE，
    // 否则 "pr2026120001" 永远匹配不上 "PR\\d{8,}"。

    /** 物料编码：{@code CAP-0402-10UF-25V} / {@code BIT-PH0-100MM-CRV} / {@code RES-0603-10K-1PCT}。 */
    private static final Pattern ITEM_CODE = Pattern.compile("[A-Z]{2,}-[A-Z0-9]{2,}-[A-Z0-9-]+",
            Pattern.CASE_INSENSITIVE);
    /** 采购申请单号：{@code PR + yyyyMM + 4 位}。 */
    private static final Pattern PR_NO = Pattern.compile("PR\\d{8,}", Pattern.CASE_INSENSITIVE);
    /** 采购订单单号：{@code PO + yyyyMM + 4 位}。 */
    private static final Pattern PO_NO = Pattern.compile("PO\\d{8,}", Pattern.CASE_INSENSITIVE);
    /** 供应商编码：{@code SUP + 4 位}。 */
    private static final Pattern SUPPLIER_CODE = Pattern.compile("SUP\\d{4}", Pattern.CASE_INSENSITIVE);

    private static final List<String> OPEN_ORDER_WORDS =
            List.of("在途", "未到货", "待收货", "还没到", "没到货");
    private static final List<String> STOCK_WORDS =
            List.of("库存", "现存", "可用量", "可用", "分配量", "安全库存");
    private static final List<String> SCORE_WORDS =
            List.of("准时率", "合格率", "绩效", "履约", "交货天数", "交付能力");
    private static final List<String> PRICE_WORDS =
            List.of("均价", "最低价", "最高价", "价格走势", "历史价", "采购价", "价格统计", "价格怎么");
    private static final List<String> SUPPLIER_LIST_WORDS =
            List.of("品类", "类别", "能做", "可选", "属于");

    private static final List<String> KB_WORDS =
            List.of("合同", "制度", "协议", "条款", "规定", "证书", "办法", "案例", "异议期",
                    "验收", "付款", "廉洁", "资质");

    private EvalRouter() {
    }

    /**
     * 问句 → 期望的只读工具方法名（对应 {@code ErpTools} 的 {@code @Tool} 方法）。
     *
     * <p>兜底是 {@code searchItem}：绝大多数含糊的物料问题都能用模糊检索起手。
     */
    public static String routeTool(String question) {
        String q = normalize(question);
        if (PR_NO.matcher(q).find()) {
            return "getRequisition";
        }
        if (PO_NO.matcher(q).find()) {
            return "getOrder";
        }
        if (containsAny(q, OPEN_ORDER_WORDS)) {
            return "getOpenOrders";
        }
        if (containsAny(q, STOCK_WORDS)) {
            return "getStock";
        }
        if (containsAny(q, SCORE_WORDS)) {
            return "getSupplierScore";
        }
        if (q.contains("供应商") && containsAny(q, SUPPLIER_LIST_WORDS)) {
            return "listSuppliersByCategory";
        }
        if (containsAny(q, PRICE_WORDS)) {
            return "getPriceStats";
        }
        // 只给了物料编码、且没问价格/库存/供应商的，是在查详情
        if (ITEM_CODE.matcher(q).find() && !q.contains("供应商")) {
            return "getItem";
        }
        return "searchItem";
    }

    /** 问句 → 期望的 AI 场景。 */
    public static AiScene routeScene(String question) {
        String q = normalize(question);
        if (q.contains("周报") || q.contains("日报")) {
            return AiScene.WEEKLY_REPORT;
        }
        if (q.contains("报价单") && (q.contains("识别") || q.contains("图片") || q.contains("ocr")
                || q.contains("截图") || q.contains("结构化"))) {
            return AiScene.QUOTE_OCR;
        }
        if (q.contains("重复") || q.contains("同一物料") || q.contains("是否同一") || q.contains("合并")) {
            return AiScene.ITEM_DEDUPE;
        }
        if (q.contains("推荐") || q.contains("比价") || q.contains("哪家好") || q.contains("选一个")
                || q.contains("帮我比")) {
            return AiScene.SOURCING_RECOMMEND;
        }
        if (q.contains("为什么") || q.contains("涨了") || q.contains("异常") || q.contains("偏高")
                || q.contains("贵了")) {
            return AiScene.ANOMALY_EXPLAIN;
        }
        if (containsAny(q, KB_WORDS)) {
            return AiScene.KB_QA;
        }
        if (q.contains("申请") || q.contains("采购一下") || q.contains("帮我买")) {
            return AiScene.PR_DRAFT;
        }
        return AiScene.GENERAL;
    }

    /** 问句里是否出现了能用来查供应商绩效的编码（评测报告用来解释"为什么没查"）。 */
    public static boolean hasSupplierCode(String question) {
        return SUPPLIER_CODE.matcher(normalize(question)).find();
    }

    private static boolean containsAny(String q, List<String> words) {
        for (String word : words) {
            if (q.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String question) {
        return question == null ? "" : question.toLowerCase(Locale.ROOT).replace('（', '(').replace('）', ')');
    }
}
