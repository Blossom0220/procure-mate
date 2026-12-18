package com.procuremate.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.procuremate.ai.AiScene;
import com.procuremate.ai.api.dto.QuoteDraft;
import com.procuremate.ai.config.AiProperties;
import com.procuremate.ai.config.ModelKey;
import com.procuremate.ai.config.PromptLoader;
import com.procuremate.ai.config.TokenMeterAdvisor;
import com.procuremate.ai.domain.AiCallLog;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.common.security.CurrentUser;
import com.procuremate.common.web.TraceIdFilter;
import com.procuremate.kb.service.KbParser;
import com.procuremate.mdm.domain.MdmItem;
import com.procuremate.mdm.domain.MdmSupplier;
import com.procuremate.mdm.infra.MdmItemRepository;
import com.procuremate.mdm.infra.MdmSupplierRepository;
import com.procuremate.sourcing.infra.ScRfqRepository;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.content.Media;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeType;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 报价单识别 S-5.1（docs/04 S-4 {@code QUOTE_OCR}，docs/03 3.6 OCR 端点）。
 *
 * <p>链路：校验闸门与文件 → 规则闸门（无线电文）→ 抽文本/转图 → 多模态模型抽表头与行
 * → 每行对齐 {@code mdm_item}（编码精确 + 名称/规格模糊）→ 低置信行进 {@code unmatched}
 * → 返回不落库的 {@link QuoteDraft}，用户确认后走既有的手工录入接口。
 *
 * <p>为什么"模型失败"统一抛 {@code 80005}（HTTP 422）而不是 {@code 90003}：OCR 是对纸面的
 * 搬运，纸面认不出来时用户唯一能做的是手工录入；用 AI 段位的"解析失败"会让人以为是 AI
 * 服务坏了，文案会误导前端显示重试按钮。docs/04 S-4 明确要求"整单失败返回 80005"。
 *
 * <p>为什么 PDF 无文本层要转图而不是直接抛错：扫描件也是报价单的常态。转图前 5 页送
 * 多模态模型（每页 150 DPI），超出部分忽略并在日志里记下，避免一份长附件把一次调用撑爆。
 *
 * <p>为什么这里显式写 {@code .call().content()} 再手工剥围栏解析，而不是 {@code .entity()}：
 * 多模态消息里带图片时 {@code .entity()} 会在用户文本后追加输出格式指令，部分 OpenAI
 * 兼容端点对"图文 + 格式指令"的组合返回的是带 ```json 围栏的字符串；手工剥围栏
 * （docs/07 边界 32）比依赖转换器更可控。
 */
@Slf4j
@Service
public class QuoteOcrService {

    /** 允许的扩展名：docs/04 S-4 规定 PDF/JPG/PNG。 */
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("pdf", "jpg", "jpeg", "png");
    private static final long MAX_BYTES = 10L * 1024 * 1024;
    private static final int MAX_PDF_PAGES = 5;
    private static final int MAX_TEXT_CHARS = 12000;
    private static final int MAX_CATALOG_ITEMS = 200;
    private static final String RETRY_HINT =
            "\n\n上次输出无法解析，请严格只输出一个合法 JSON 对象，不要 Markdown 围栏。";

    /** 编码精确命中且主数据存在时的行置信度（docs/03 3.6 示例值）。 */
    private static final double EXACT_CODE_CONFIDENCE = 0.95;
    private static final double EXACT_NAME_AND_SPEC_CONFIDENCE = 0.95;
    private static final double EXACT_NAME_CONFIDENCE = 0.85;
    private static final double CONTAINS_NAME_CONFIDENCE = 0.75;
    private static final double CONTAINS_NAME_AND_SPEC_CONFIDENCE = 0.80;
    private static final double NEED_CONFIRM_OVERALL = 0.85;

    private final ScRfqRepository rfqRepository;
    private final MdmItemRepository itemRepository;
    private final MdmSupplierRepository supplierRepository;
    private final KbParser kbParser;
    private final PromptLoader promptLoader;
    private final ChatClient chatClient;
    private final TokenMeterAdvisor meter;
    private final AiGate gate;
    private final AiProperties properties;
    private final ModelKey modelKey;
    private final ObjectMapper objectMapper;
    private final double matchThreshold;

    public QuoteOcrService(ScRfqRepository rfqRepository,
                           MdmItemRepository itemRepository,
                           MdmSupplierRepository supplierRepository,
                           KbParser kbParser,
                           PromptLoader promptLoader,
                           ChatClient chatClient,
                           TokenMeterAdvisor meter,
                           AiGate gate,
                           @Qualifier("aiProperties") AiProperties properties,
                           ModelKey modelKey,
                           ObjectMapper objectMapper,
                           @Value("${ai.ocr.confidence-threshold:0.6}") double matchThreshold) {
        this.rfqRepository = rfqRepository;
        this.itemRepository = itemRepository;
        this.supplierRepository = supplierRepository;
        this.kbParser = kbParser;
        this.promptLoader = promptLoader;
        this.chatClient = chatClient;
        this.meter = meter;
        this.gate = gate;
        this.properties = properties;
        this.modelKey = modelKey;
        this.objectMapper = objectMapper;
        this.matchThreshold = matchThreshold;
    }

    /**
     * 识别报价单草稿。
     *
     * <p>顺序有讲究：先过闸门（AI 关闭直接 90006，不碰文件），再验请求与询价单，
     * 再判定模型是否配好（没配 Key 也给出 80005 而不是让用户等模型 401）。
     */
    public QuoteDraft ocr(Long rfqId, MultipartFile file) {
        Long userId = CurrentUser.id();
        long startedAt = System.currentTimeMillis();
        String fileName = file == null || file.getOriginalFilename() == null
                ? "" : file.getOriginalFilename();
        try (AiGate.Lease lease = gate.enter(userId, AiScene.QUOTE_OCR, "报价单识别 " + fileName)) {
            byte[] bytes = readAndValidate(file, fileName);
            if (rfqId == null || !rfqRepository.existsById(rfqId)) {
                throw new BizException(ErrorCode.NOT_FOUND, "询价单不存在：" + rfqId, null);
            }
            if (!modelKey.configured()) {
                throw new BizException(ErrorCode.QUOTE_OCR_FAILED,
                        "报价单识别失败：尚未配置模型 API Key，请手工录入", null);
            }
            ParsedInput input = extract(bytes, fileName);
            JsonNode root = callModel(input, startedAt);
            return toDraft(root);
        }
    }

    // ---------------------------------------------------------------- 文件与抽取

    private byte[] readAndValidate(MultipartFile file, String fileName) {
        if (file == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请上传报价单文件（file）", null);
        }
        if (file.isEmpty()) {
            throw new BizException(ErrorCode.QUOTE_OCR_FAILED,
                    "报价单文件为空，请重新上传或手工录入", null);
        }
        String extension = extensionOf(fileName);
        if (extension == null || !ALLOWED_EXTENSIONS.contains(extension)) {
            throw new BizException(ErrorCode.FILE_TYPE_UNSUPPORTED,
                    "报价单仅支持 PDF/JPG/PNG 格式，请手工录入", null);
        }
        if (file.getSize() > MAX_BYTES) {
            throw new BizException(ErrorCode.FILE_TOO_LARGE, "报价单文件不能超过 10MB", null);
        }
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new BizException(ErrorCode.QUOTE_OCR_FAILED,
                    "报价单文件读取失败，请手工录入", null);
        }
    }

    /**
     * 抽出送模型的输入：PDF 先走文本层（Tika），文本层为空再渲染成图片；
     * 图片直接作为图片消息。PDF 文本层解析失败也按 OCR 失败处理（80005），不暴露成文档模块的 80001。
     */
    private ParsedInput extract(byte[] bytes, String fileName) {
        String extension = extensionOf(fileName);
        if ("pdf".equals(extension)) {
            String text;
            try {
                text = kbParser.parse(bytes, fileName);
            } catch (BizException e) {
                throw new BizException(ErrorCode.QUOTE_OCR_FAILED,
                        "PDF 解析失败，请手工录入", null);
            }
            if (text != null && !text.isBlank()) {
                return ParsedInput.text(truncate(text.trim()));
            }
            List<Media> pages = renderPdfPages(bytes, fileName);
            if (pages.isEmpty()) {
                throw new BizException(ErrorCode.QUOTE_OCR_FAILED,
                        "PDF 无有效文本内容，无法识别，请手工录入", null);
            }
            return ParsedInput.images(pages);
        }
        return ParsedInput.images(List.of(imageMedia(bytes, extension)));
    }

    private List<Media> renderPdfPages(byte[] bytes, String baseName) {
        List<Media> pages = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(bytes)) {
            int count = Math.min(document.getNumberOfPages(), MAX_PDF_PAGES);
            if (document.getNumberOfPages() > MAX_PDF_PAGES) {
                log.info("报价单 PDF 共 {} 页，仅识别前 {} 页: {}", document.getNumberOfPages(), MAX_PDF_PAGES, baseName);
            }
            PDFRenderer renderer = new PDFRenderer(document);
            for (int i = 0; i < count; i++) {
                BufferedImage image = renderer.renderImageWithDPI(i, 150f, ImageType.RGB);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                ImageIO.write(image, "png", out);
                String pageName = "quote-page-" + (i + 1) + ".png";
                pages.add(new Media(MimeType.valueOf("image/png"), new ByteArrayResource(out.toByteArray()) {
                    @Override
                    public String getFilename() {
                        return pageName;
                    }
                }));
            }
        } catch (IOException | RuntimeException e) {
            log.warn("报价单 PDF 转图失败: file={}, err={}", baseName, e.toString());
            throw new BizException(ErrorCode.QUOTE_OCR_FAILED,
                    "PDF 转图失败，请手工录入", null);
        }
        return pages;
    }

    private Media imageMedia(byte[] bytes, String extension) {
        String mime = "png".equals(extension) ? "image/png" : "image/jpeg";
        String filename = "quote." + extension;
        return new Media(MimeType.valueOf(mime), new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return filename;
            }
        });
    }

    // ---------------------------------------------------------------- 模型调用

    private JsonNode callModel(ParsedInput input, long startedAt) {
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        AiCallLog logRow = meter.newLog(traceId, AiScene.QUOTE_OCR.name(), properties.getModelName());
        String catalog = catalogText();
        String baseUserText = input.text() != null
                ? "请识别以下报价单文本中的表头与明细行：\n" + input.text() + catalog
                : "请识别报价单文件中的表头与明细行（供应商、报价日期、有效期、每行的物料描述、规格、数量、单位、单价）。"
                + catalog;
        RuntimeException lastError = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            String userText = attempt == 0 ? baseUserText : baseUserText + RETRY_HINT;
            try {
                String content = chatClient.prompt()
                        .system(promptLoader.get(AiScene.QUOTE_OCR))
                        .user(spec -> {
                            spec.text(userText);
                            if (input.media() != null && !input.media().isEmpty()) {
                                spec.media(input.media().toArray(new Media[0]));
                            }
                        })
                        .advisors(a -> a.param(TokenMeterAdvisor.CTX_LOG, logRow))
                        .call()
                        .content();
                if (content == null || content.isBlank()) {
                    throw new IllegalStateException("模型返回空内容");
                }
                JsonNode root = objectMapper.readTree(stripFence(content));
                if (root == null || !root.isObject()) {
                    throw new IllegalStateException("模型输出不是 JSON 对象");
                }
                logRow.setLatencyMs(elapsed(startedAt));
                meter.save(logRow);
                return root;
            } catch (Exception e) {
                lastError = e instanceof RuntimeException re ? re : new IllegalStateException(e.getMessage(), e);
                log.warn("QUOTE_OCR 模型调用失败（第 {} 次）: {}", attempt + 1, e.toString());
            }
        }
        log.warn("QUOTE_OCR 两次尝试均失败: {}", lastError == null ? "未知错误" : lastError.toString());
        meter.recordFailure(logRow, ErrorCode.AI_PARSE_FAILED.code(), elapsed(startedAt));
        throw new BizException(ErrorCode.QUOTE_OCR_FAILED,
                "报价单识别失败，请重试或手工录入", null);
    }

    /** 物料主数据目录（最多 200 条），让模型尽量对齐到已有编码；超出部分要求按名称填写、编码留空。 */
    private String catalogText() {
        List<MdmItem> items = sortedItems(itemRepository.findAll());
        if (items.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder("\n\n【主数据物料目录（编码|名称|规格|单位，最多 ")
                .append(MAX_CATALOG_ITEMS).append(" 条）】\n");
        for (int i = 0; i < Math.min(items.size(), MAX_CATALOG_ITEMS); i++) {
            MdmItem item = items.get(i);
            builder.append(nullToEmpty(item.getCode())).append('|')
                    .append(nullToEmpty(item.getName())).append('|')
                    .append(nullToEmpty(item.getSpec())).append('|')
                    .append(nullToEmpty(item.getUnit())).append('\n');
        }
        if (items.size() > MAX_CATALOG_ITEMS) {
            builder.append("（其余物料未列出，请按名称填写，编码留空）\n");
        }
        return builder.toString();
    }

    // ---------------------------------------------------------------- 结果映射

    private QuoteDraft toDraft(JsonNode root) {
        List<MdmItem> items = sortedItems(itemRepository.findAll());
        Map<String, MdmItem> byCode = new LinkedHashMap<>();
        for (MdmItem item : items) {
            if (item.getCode() != null) {
                byCode.put(item.getCode().trim().toUpperCase(Locale.ROOT), item);
            }
        }
        String supplierName = text(root, "supplierName");
        String supplierCode = resolveSupplier(supplierName);
        LocalDate validUntil = parseDate(text(root, "validUntil"));

        List<QuoteDraft.Line> lines = new ArrayList<>();
        List<QuoteDraft.Unmatched> unmatched = new ArrayList<>();
        JsonNode lineNodes = root.path("lines");
        int rawLineCount = 0;
        if (lineNodes.isArray()) {
            for (JsonNode node : lineNodes) {
                String rawCode = text(node, "itemCode");
                String rawName = text(node, "itemName");
                String rawSpec = text(node, "spec");
                String rawQty = text(node, "qty");
                String rawPrice = text(node, "unitPrice");
                String remark = text(node, "remark");
                String rawText = joinNonBlank(rawCode, rawName, rawSpec, remark);
                if (rawText == null) {
                    continue;
                }
                rawLineCount++;
                MatchResult match = matchItem(rawCode, rawName, rawSpec, items, byCode);
                if (match.item != null) {
                    lines.add(new QuoteDraft.Line(
                            match.item.getCode(),
                            match.item.getName(),
                            blankToNull(rawPrice),
                            blankToNull(rawQty),
                            round2(match.confidence)));
                } else {
                    unmatched.add(new QuoteDraft.Unmatched(rawText, match.reason));
                }
            }
        }
        if (rawLineCount == 0) {
            String remark = text(root, "remark");
            throw new BizException(ErrorCode.QUOTE_OCR_FAILED,
                    "报价单识别失败：" + (remark == null ? "未识别到有效物料明细" : remark) + "，请手工录入",
                    null);
        }
        double confidence = round2(lines.stream().mapToDouble(QuoteDraft.Line::matchConfidence).average().orElse(0));
        boolean needConfirm = supplierCode == null
                || !unmatched.isEmpty()
                || confidence < NEED_CONFIRM_OVERALL
                || lines.stream().anyMatch(l -> l.matchConfidence() < EXACT_CODE_CONFIDENCE);
        return new QuoteDraft(supplierCode, confidence, validUntil, lines, unmatched, needConfirm);
    }

    private MatchResult matchItem(String rawCode, String rawName, String rawSpec,
                                  List<MdmItem> items, Map<String, MdmItem> byCode) {
        if (rawCode != null) {
            MdmItem exact = byCode.get(rawCode.trim().toUpperCase(Locale.ROOT));
            if (exact != null) {
                return new MatchResult(exact, EXACT_CODE_CONFIDENCE, null);
            }
        }
        if (rawName == null) {
            return new MatchResult(null, 0,
                    rawCode != null ? "物料编码 " + rawCode + " 不存在且无物料名称可供匹配" : "缺少物料编码与名称");
        }
        double bestScore = 0;
        List<MdmItem> best = new ArrayList<>();
        for (MdmItem item : items) {
            double score = nameScore(rawName, rawSpec, item);
            if (score > bestScore + 1e-9) {
                bestScore = score;
                best.clear();
                best.add(item);
            } else if (Math.abs(score - bestScore) <= 1e-9 && score > 0) {
                best.add(item);
            }
        }
        if (bestScore < matchThreshold) {
            return new MatchResult(null, bestScore, "物料匹配置信度低于阈值（" + round2(bestScore) + "）");
        }
        if (best.size() > 1) {
            return new MatchResult(null, bestScore, "匹配到多个候选物料（" + best.size() + " 个），无法确定");
        }
        return new MatchResult(best.get(0), bestScore, null);
    }

    /**
     * 名称/规格打分（0–0.95）：只认"同名/包含"这类可解释规则，不做语义模型猜测——
     * 预算是硬约束，猜错物料编码比标成待确认更贵。
     */
    private double nameScore(String rawName, String rawSpec, MdmItem item) {
        String name = compact(rawName);
        String itemName = compact(item.getName());
        if (name.isEmpty() || itemName.isEmpty()) {
            return 0;
        }
        String spec = compact(rawSpec);
        String itemSpec = compact(item.getSpec());
        boolean specMatches = !spec.isEmpty() && !itemSpec.isEmpty()
                && (spec.equals(itemSpec) || spec.contains(itemSpec) || itemSpec.contains(spec));
        if (name.equals(itemName)) {
            return specMatches ? EXACT_NAME_AND_SPEC_CONFIDENCE : EXACT_NAME_CONFIDENCE;
        }
        if (name.contains(itemName) || itemName.contains(name)) {
            return specMatches ? CONTAINS_NAME_AND_SPEC_CONFIDENCE : CONTAINS_NAME_CONFIDENCE;
        }
        return 0;
    }

    private String resolveSupplier(String supplierName) {
        if (supplierName == null || supplierName.isBlank()) {
            return null;
        }
        String needle = supplierName.trim();
        for (MdmSupplier supplier : supplierRepository.findAllByOrderByCodeAsc()) {
            if (supplier.getCode() != null && supplier.getCode().equalsIgnoreCase(needle)) {
                return supplier.getCode();
            }
            if (supplier.getName() != null && supplier.getName().trim().equalsIgnoreCase(needle)) {
                return supplier.getCode();
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- 小工具

    static String stripFence(String raw) {
        String text = raw.strip();
        if (text.startsWith("```")) {
            int newline = text.indexOf('\n');
            if (newline > 0) {
                text = text.substring(newline + 1);
            }
            if (text.endsWith("```")) {
                text = text.substring(0, text.length() - 3);
            }
            text = text.strip();
        }
        if (!text.startsWith("{")) {
            int start = text.indexOf('{');
            int end = text.lastIndexOf('}');
            if (start >= 0 && end > start) {
                text = text.substring(start, end + 1);
            }
        }
        return text;
    }

    private static List<MdmItem> sortedItems(List<MdmItem> items) {
        List<MdmItem> sorted = new ArrayList<>(items);
        sorted.sort(Comparator.comparing(item -> nullToEmpty(item.getCode())));
        return sorted;
    }

    private static String extensionOf(String fileName) {
        if (fileName == null) {
            return null;
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return null;
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String compact(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replaceAll("\\s+", "").trim().toLowerCase(Locale.ROOT);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull() || value.isMissingNode()) {
            return null;
        }
        String text = value.asText();
        if (text == null) {
            return null;
        }
        text = text.trim();
        return text.isEmpty() ? null : text;
    }

    private static String blankToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String nullToEmpty(String raw) {
        return raw == null ? "" : raw;
    }

    private static String joinNonBlank(String... parts) {
        StringBuilder builder = new StringBuilder();
        for (String part : parts) {
            if (part != null && !part.isBlank()) {
                if (!builder.isEmpty()) {
                    builder.append(' ');
                }
                builder.append(part.trim());
            }
        }
        return builder.isEmpty() ? null : builder.toString();
    }

    private static String truncate(String text) {
        if (text.length() <= MAX_TEXT_CHARS) {
            return text;
        }
        return text.substring(0, MAX_TEXT_CHARS) + "\n…（文本过长已截断）";
    }

    private static LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        List<DateTimeFormatter> formatters = List.of(
                DateTimeFormatter.ISO_LOCAL_DATE,
                DateTimeFormatter.ofPattern("yyyy/M/d"),
                DateTimeFormatter.ofPattern("yyyy.M.d"),
                DateTimeFormatter.ofPattern("yyyyMMdd"),
                DateTimeFormatter.ofPattern("yyyy年M月d日"));
        for (DateTimeFormatter formatter : formatters) {
            try {
                return LocalDate.parse(text, formatter);
            } catch (RuntimeException ignored) {
                // 尝试下一种格式
            }
        }
        return null;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static int elapsed(long startedAt) {
        return (int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - startedAt);
    }

    /** 送模型的输入：要么纯文本，要么一组图片（PDF 无文本层时可能是多页）。 */
    private record ParsedInput(String text, List<Media> media) {
        static ParsedInput text(String text) {
            return new ParsedInput(text, List.of());
        }

        static ParsedInput images(List<Media> media) {
            return new ParsedInput(null, media);
        }
    }

    private record MatchResult(MdmItem item, double confidence, String reason) {
    }
}
