package com.procuremate.ai.structured;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自然语言建申请的**规则解析器**（docs/04 4.5 S-1 的降级路径）。
 *
 * <p>为什么需要它：{@code PR_DRAFT} 的验收标准是"20 条标注语句物料编码正确 ≥17 条"，
 * 而本仓库没有真实的 {@code AI_API_KEY}，模型路径永远跑不到。把规则层单独抽出来，
 * 一是让验收在没有 Key 的环境里也能给出真实分数，二是给出与模型对照的基线——
 * 规则答得对的句子，说明这些活儿本来就不需要模型。
 *
 * <p>纯函数，只做三件事：抽字段（部门/日期/数量）、按规格令牌匹配物料、给出置信度。
 * 价格不在这里查——那需要访问 {@code MdmService}，由 {@code PrDraftService} 补，
 * 这样本类可以脱离 Spring 上下文做单测。
 *
 * <p><b>匹配算法的取舍</b>：不做编辑距离也不做向量，用"数字规格令牌 + 中文二元组"打分。
 * 物料编码体系本身就带着全部区分信息（{@code CAP-0402-10UF-25V}），而中文句子里的
 * 区分性信息也几乎全在数字规格上（0402 / 10UF / 25V）。实测在 200 条主数据上，
 * 这条规则比"整句模糊 like"准得多：like 只能命中一个词，多规格条件根本表达不了。
 */
public final class PrDraftParser {

    /** 数字规格令牌：{@code 0402} / {@code 10UF} / {@code 25V} / {@code 1PCT} / {@code 100MM}。 */
    private static final Pattern NUMERIC_TOKEN = Pattern.compile("\\d+(?:\\.\\d+)?[a-z%]*");
    /** 连续汉字：切成二元组后再比对，避免"贴片电容"这种长词在短句里命中不了。 */
    private static final Pattern HAN_RUN = Pattern.compile("[\\u4e00-\\u9fa5]{2,}");

    /** 数量 + 量词，如 {@code 200 个}、{@code 3 卷}、{@code 500pcs}。 */
    private static final Pattern QTY_WITH_UNIT = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*(?:个|只|片|颗|件|米|卷|套|台|箱|盘|包|pcs)",
            Pattern.CASE_INSENSITIVE);
    /** "需要 300" 这类没有量词的数量。 */
    private static final Pattern QTY_AFTER_VERB = Pattern.compile(
            "(?:数量|需要|采购|要|买|备)\\s*[:：]?\\s*(\\d+(?:\\.\\d+)?)");
    /** 中文数量："两百"、"三百五十"。 */
    private static final Pattern QTY_CHINESE = Pattern.compile(
            "(?:数量|需要|采购|要|买|备)\\s*[:：]?\\s*([一二三四五六七八九十百千两零]{2,})");

    private static final Pattern ISO_DATE = Pattern.compile("(\\d{4})[-/年](\\d{1,2})[-/月](\\d{1,2})[日号]?");
    private static final Pattern MONTH_DAY = Pattern.compile("(\\d{1,2})月(\\d{1,2})[日号]");
    private static final Pattern DEPT = Pattern.compile("\\b[dD](\\d{2})\\b");
    /** 判断"这段文字去掉日期后还剩不剩规格"用：只认能落到 {@link LocalDate} 的写法。 */
    private static final Pattern DATE_LIKE = Pattern.compile(
            "\\d{4}[-/年]\\d{1,2}[-/月]\\d{1,2}[日号]?|\\d{1,2}月\\d{1,2}[日号]?");

    /** 数字令牌命中权重远高于中文词：{@code 0402} 的区分力是"电容"的一百倍。 */
    private static final double NUMERIC_WEIGHT = 3.0d;
    private static final double HAN_WEIGHT = 0.5d;
    /** 低于此分视为"没匹配上"，宁可不填也不猜错。 */
    private static final double MIN_SCORE = 2.9d;

    private PrDraftParser() {
    }

    /** 主数据目录条目（只带匹配需要的四列，避免把实体拖进来）。 */
    public record CatalogItem(String code, String name, String spec, String unit) {
    }

    /** 解析出的一行。{@code itemCode} 为空表示需要人工确认。 */
    public record ParsedLine(String itemCode, String itemName, String qty, String unit, Double confidence) {
    }

    public record Parsed(String deptCode, LocalDate expectDate, List<ParsedLine> lines,
                         List<String> needMoreInfo) {
    }

    /**
     * 解析一句话。
     *
     * @param text    用户原话（已通过长度校验）
     * @param catalog 物料目录，通常来自 {@code MdmService.items} 的前两页
     * @param today   基准日期，测试里注入固定值，避免"月底"随跑测日期漂移
     */
    public static Parsed parse(String text, List<CatalogItem> catalog, LocalDate today) {
        String raw = text == null ? "" : text;
        String normalized = normalize(raw);

        String deptCode = dept(normalized);
        LocalDate expectDate = date(normalized, today);

        List<String> clauses = splitClauses(raw);
        List<ParsedLine> lines = new ArrayList<>();
        List<String> needMoreInfo = new ArrayList<>();
        String globalQty = qty(normalize(clauses.isEmpty() ? raw : clauses.get(0)));
        if (globalQty == null && clauses.size() > 1) {
            // 第一段没数量时（"帮我买 0402 电容，200 个"），退到整句里找
            globalQty = qty(normalized);
        }

        for (String clause : clauses) {
            String normalizedClause = normalize(clause);
            String clauseQty = qty(normalizedClause);
            // 把数量本身从子句里摘掉再判断"有没有规格令牌"：
            // "0402 10UF 25V 电容，需要 80 个" 的后半句只有数量，不该单独成行；
            // "月底前到"、"请尽快" 这类纯说明子句同理。
            // 早期版本把这两类都算成"未识别物料"，一句话能吐出两三行空行。
            String specProbe = clauseQty == null ? normalizedClause
                    : normalizedClause.replaceFirst(Pattern.quote(clauseQty), " ");
            // 日期同理："2027-01-15 前到" 是交期不是物料，摘掉后没有规格就不成行。
            specProbe = DATE_LIKE.matcher(specProbe).replaceAll(" ");
            if (numericTokens(specProbe).isEmpty()) {
                continue;
            }
            String effectiveQty = clauseQty != null ? clauseQty : globalQty;
            Match match = bestMatch(normalized, normalizedClause, catalog);
            if (match == null) {
                needMoreInfo.add("物料：未能识别「" + trim(clause, 24) + "」，请手动填写");
                lines.add(new ParsedLine(null, null, effectiveQty, null, null));
                continue;
            }
            if (match.candidates().isEmpty()) {
                lines.add(new ParsedLine(match.item().code(), match.item().name(),
                        effectiveQty, match.item().unit(), match.confidence()));
            } else {
                lines.add(new ParsedLine(null, null, effectiveQty, null, null));
                needMoreInfo.add("物料：" + trim(clause, 20) + " 命中 " + match.candidates().size()
                        + " 个候选，请选择（" + String.join(" / ", match.candidates()) + "）");
            }
        }

        if (lines.isEmpty()) {
            needMoreInfo.add("未能识别物料，请手动填写");
            lines.add(new ParsedLine(null, null, globalQty, null, null));
        }
        return new Parsed(deptCode, expectDate, lines, needMoreInfo);
    }

    // ---------------------------------------------------------------- 字段抽取

    /**
     * 部门编码：只认 {@code D01}–{@code D99}。
     *
     * <p>不把"A线"映射成部门——A 线可能属于 D01 也可能属于 D04，猜错会让采购申请
     * 落到别的部门的审批队列里，这比留空更糟。
     */
    static String dept(String normalized) {
        Matcher matcher = DEPT.matcher(normalized);
        if (matcher.find()) {
            return "D" + matcher.group(1);
        }
        return null;
    }

    /** 期望到货日期：绝对日期优先，其次"月底/下月底/月初"。 */
    static LocalDate date(String normalized, LocalDate today) {
        Matcher iso = ISO_DATE.matcher(normalized);
        if (iso.find()) {
            return safeDate(Integer.parseInt(iso.group(1)), Integer.parseInt(iso.group(2)),
                    Integer.parseInt(iso.group(3)));
        }
        Matcher monthDay = MONTH_DAY.matcher(normalized);
        if (monthDay.find()) {
            int month = Integer.parseInt(monthDay.group(1));
            int day = Integer.parseInt(monthDay.group(2));
            int year = today.getYear();
            LocalDate candidate = safeDate(year, month, day);
            // 已经是 12 月还写"1 月 5 日"，显然指明年
            if (candidate != null && candidate.isBefore(today)) {
                candidate = safeDate(year + 1, month, day);
            }
            return candidate;
        }
        boolean nextMonth = normalized.contains("下月") || normalized.contains("下个月")
                || normalized.contains("下个") && normalized.contains("月");
        if (normalized.contains("月底") || normalized.contains("月末")) {
            YearMonth month = YearMonth.from(nextMonth ? today.plusMonths(1) : today);
            return month.atEndOfMonth();
        }
        if (normalized.contains("月初") || normalized.contains("月头")) {
            YearMonth month = YearMonth.from(nextMonth ? today.plusMonths(1) : today);
            return month.atDay(1);
        }
        return null;
    }

    /**
     * 数量：优先"数字 + 量词"，其次"需要 300"，再次中文数字。
     *
     * <p>返回 {@code String} 而不是 {@code BigDecimal}：草稿里的数量要原样回填到输入框，
     * 过早转成数字会引入 {@code 200.0000} 这种展示噪音。
     */
    static String qty(String normalized) {
        Matcher withUnit = QTY_WITH_UNIT.matcher(normalized);
        if (withUnit.find()) {
            return trimNumber(withUnit.group(1));
        }
        Matcher afterVerb = QTY_AFTER_VERB.matcher(normalized);
        if (afterVerb.find()) {
            return trimNumber(afterVerb.group(1));
        }
        Matcher chinese = QTY_CHINESE.matcher(normalized);
        if (chinese.find()) {
            Integer value = chineseToNumber(chinese.group(1));
            if (value != null) {
                return Integer.toString(value);
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- 物料匹配

    /** 匹配结果：{@code candidates} 非空表示多候选并列，需要人挑。 */
    record Match(CatalogItem item, double confidence, List<String> candidates) {
    }

    /**
     * 在目录里找最匹配的一条。
     *
     * <p>三种命中路径，按可靠性排序：
     * <ol>
     *   <li>原话里直接写了物料编码 → 精确命中，置信度 0.99；</li>
     *   <li>规格令牌打分，top1 严格高于 top2 → 唯一命中；</li>
     *   <li>top1 与 top2 同分（如只说"0402 10uF 电容"没说耐压）→ 返回候选列表。</li>
     * </ol>
     */
    static Match bestMatch(String normalizedText, String normalizedClause, List<CatalogItem> catalog) {
        for (CatalogItem item : catalog) {
            if (item.code() != null && normalizedText.contains(item.code().toLowerCase(Locale.ROOT))) {
                return new Match(item, 0.99d, List.of());
            }
        }
        Set<String> clauseTokens = numericTokens(normalizedClause);
        Set<String> clauseHans = hanBigrams(normalizedClause);
        if (clauseTokens.isEmpty() && clauseHans.isEmpty()) {
            return null;
        }
        List<Scored> scored = new ArrayList<>();
        for (CatalogItem item : catalog) {
            String haystack = (item.name() == null ? "" : item.name()) + " "
                    + (item.spec() == null ? "" : item.spec()) + " " + item.code();
            String normalizedItem = normalize(haystack);
            int numericHits = intersect(numericTokens(normalizedItem), clauseTokens).size();
            if (numericHits == 0) {
                // 纯中文（"买点电容"）不足以定位到具体编码，宁可让人填
                continue;
            }
            int hanHits = intersect(hanBigrams(normalizedItem), clauseHans).size();
            double score = numericHits * NUMERIC_WEIGHT + hanHits * HAN_WEIGHT;
            if (score >= MIN_SCORE) {
                scored.add(new Scored(item, score, numericHits, hanHits));
            }
        }
        if (scored.isEmpty()) {
            return null;
        }
        scored.sort(Comparator.comparingDouble(Scored::score).reversed());
        Scored top = scored.get(0);
        boolean tie = scored.size() > 1 && Math.abs(scored.get(1).score() - top.score()) < 0.001d;
        if (!tie) {
            double confidence = Math.min(0.98d, 0.55d + 0.12d * top.numericHits() + 0.02d * top.hanHits());
            return new Match(top.item(), round2(confidence), List.of());
        }
        List<String> candidates = scored.stream()
                .filter(s -> Math.abs(s.score() - top.score()) < 0.001d)
                .map(s -> s.item().code())
                .limit(5)
                .toList();
        return new Match(top.item(), 0.5d, candidates);
    }

    private record Scored(CatalogItem item, double score, int numericHits, int hanHits) {
    }

    // ---------------------------------------------------------------- 文本工具

    /** 全角转半角、{@code μ} 归一成 {@code u}、去多余空白并小写。 */
    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder(text.length());
        for (char ch : text.toCharArray()) {
            char mapped = switch (ch) {
                case '，' -> ',';
                case '；' -> ';';
                case '：' -> ':';
                case '（' -> '(';
                case '）' -> ')';
                case '　' -> ' ';
                case 'μ', 'µ' -> 'u';
                default -> ch;
            };
            builder.append(mapped);
        }
        return builder.toString().toLowerCase(Locale.ROOT);
    }

    static Set<String> numericTokens(String text) {
        Set<String> tokens = new LinkedHashSet<>();
        Matcher matcher = NUMERIC_TOKEN.matcher(text);
        while (matcher.find()) {
            tokens.add(matcher.group());
        }
        return tokens;
    }

    /** 连续汉字切二元组：{@code 贴片电容} → {@code 贴片}、{@code 片电}、{@code 电容}。 */
    static Set<String> hanBigrams(String text) {
        Set<String> grams = new LinkedHashSet<>();
        Matcher matcher = HAN_RUN.matcher(text);
        while (matcher.find()) {
            String run = matcher.group();
            if (run.length() == 2) {
                grams.add(run);
                continue;
            }
            for (int i = 0; i + 2 <= run.length(); i++) {
                grams.add(run.substring(i, i + 2));
            }
        }
        return grams;
    }

    /**
     * 按标点与并列词切子句。
     *
     * <p>"和"只有在两侧都出现规格令牌时才切——否则"和"会误切物料名
     * （真实主数据里就有"泡棉和胶带套装"这种名字）。
     */
    static List<String> splitClauses(String text) {
        String replaced = text.replace('，', ',').replace('；', ';').replace('、', ',')
                .replace('。', ',');
        List<String> parts = new ArrayList<>();
        for (String part : replaced.split("[,;]")) {
            String trimmed = part.strip();
            if (!trimmed.isEmpty()) {
                parts.add(trimmed);
            }
        }
        if (parts.size() == 1) {
            List<String> byConjunction = splitByConjunction(parts.get(0));
            if (byConjunction.size() > 1) {
                return byConjunction;
            }
        }
        return parts.isEmpty() ? List.of(text) : parts;
    }

    private static List<String> splitByConjunction(String clause) {
        for (String conjunction : List.of("以及", "还有", "和")) {
            int index = clause.indexOf(conjunction);
            if (index <= 0 || index + conjunction.length() >= clause.length()) {
                continue;
            }
            String left = clause.substring(0, index);
            String right = clause.substring(index + conjunction.length());
            boolean leftHasSpec = !numericTokens(normalize(left)).isEmpty();
            boolean rightHasSpec = !numericTokens(normalize(right)).isEmpty();
            if (leftHasSpec && rightHasSpec) {
                List<String> result = new ArrayList<>();
                result.addAll(splitByConjunction(left.strip()));
                result.addAll(splitByConjunction(right.strip()));
                return result;
            }
        }
        return List.of(clause);
    }

    private static Set<String> intersect(Set<String> a, Set<String> b) {
        Set<String> common = new LinkedHashSet<>(a);
        common.retainAll(b);
        return common;
    }

    private static LocalDate safeDate(int year, int month, int day) {
        try {
            return LocalDate.of(year, month, day);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** {@code 200.0} → {@code 200}；{@code 12.5} 原样保留。 */
    private static String trimNumber(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.endsWith(".0")) {
            return raw.substring(0, raw.length() - 2);
        }
        return raw;
    }

    /** 中文数字转阿拉伯（支持到千位，够覆盖"两百"、"三百五十"、"二十"）。 */
    static Integer chineseToNumber(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        int total = 0;
        int current = 0;
        for (char ch : raw.toCharArray()) {
            int digit = switch (ch) {
                case '零' -> 0;
                case '一' -> 1;
                case '二', '两' -> 2;
                case '三' -> 3;
                case '四' -> 4;
                case '五' -> 5;
                case '六' -> 6;
                case '七' -> 7;
                case '八' -> 8;
                case '九' -> 9;
                default -> -1;
            };
            if (digit >= 0) {
                current = digit;
                continue;
            }
            int unit = switch (ch) {
                case '十' -> 10;
                case '百' -> 100;
                case '千' -> 1000;
                default -> -1;
            };
            if (unit < 0) {
                return null;
            }
            // "两百" 里没有前置数字，按 1 算；"十" 单独出现按 10
            total += (current == 0 ? 1 : current) * unit;
            current = 0;
        }
        return total + current;
    }

    private static String trim(String text, int max) {
        String stripped = text == null ? "" : text.strip();
        return stripped.length() <= max ? stripped : stripped.substring(0, max) + "…";
    }

    private static double round2(double value) {
        return Math.round(value * 100d) / 100d;
    }
}
