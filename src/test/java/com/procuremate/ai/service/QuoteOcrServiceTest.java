package com.procuremate.ai.service;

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
import com.procuremate.kb.service.KbParser;
import com.procuremate.mdm.domain.MdmItem;
import com.procuremate.mdm.domain.MdmSupplier;
import com.procuremate.mdm.infra.MdmItemRepository;
import com.procuremate.mdm.infra.MdmSupplierRepository;
import com.procuremate.sourcing.infra.ScRfqRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 报价单识别单测（T5.1）。
 *
 * <p>覆盖三类承诺：
 * <ol>
 *   <li>文件与闸门校验在前——坏请求/无 Key/禁用场景不会去碰模型；</li>
 *   <li>模型输出只认主数据里存在的物料编码；名称/规格模糊匹配有阈值、有并列拦截；</li>
 *   <li>失败时明确 80005 提示手工录入，不把半截结果当草稿返回。</li>
 * </ol>
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class QuoteOcrServiceTest {

    private static final String CAP_CODE = "CAP-0402-10UF-25V";
    private static final String RES_CODE = "RES-0603-10K";
    private static final String SUPPLIER_CODE = "SUP0001";
    private static final String SUPPLIER_NAME = "深圳市华芯电子有限公司";

    @Mock
    private ScRfqRepository rfqRepository;
    @Mock
    private MdmItemRepository itemRepository;
    @Mock
    private MdmSupplierRepository supplierRepository;
    @Mock
    private KbParser kbParser;
    @Mock
    private PromptLoader promptLoader;
    @Mock
    private ChatClient chatClient;
    @Mock
    private ChatClient.ChatClientRequestSpec requestSpec;
    @Mock
    private ChatClient.CallResponseSpec responseSpec;
    @Mock
    private TokenMeterAdvisor meter;
    @Mock
    private AiGate gate;
    @Mock
    private ModelKey modelKey;

    private AiProperties properties;
    private QuoteOcrService service;

    @BeforeEach
    void setUp() {
        properties = new AiProperties();
        service = new QuoteOcrService(rfqRepository, itemRepository, supplierRepository, kbParser,
                promptLoader, chatClient, meter, gate, properties, modelKey, new ObjectMapper(), 0.6);

        AiGate.Lease lease = mock(AiGate.Lease.class);
        lenient().when(gate.enter(any(), any(), anyString())).thenReturn(lease);
        lenient().when(meter.newLog(any(), anyString(), anyString())).thenReturn(new AiCallLog());
        lenient().when(promptLoader.get(AiScene.QUOTE_OCR)).thenReturn("system");
        lenient().when(rfqRepository.existsById(1L)).thenReturn(true);
    }

    // ---------------------------------------------------------------- 校验前置

    @Test
    @DisplayName("闸门拒绝（AI 关闭）：直接 90006，不校验文件也不调模型")
    void gateDisabledWinsOverFileValidation() {
        when(gate.enter(any(), any(), anyString()))
                .thenThrow(new BizException(ErrorCode.AI_DISABLED));

        assertThatThrownBy(() -> service.ocr(1L, null))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.AI_DISABLED));

        verify(kbParser, never()).parse(any(), anyString());
        verify(chatClient, never()).prompt();
    }

    @Test
    @DisplayName("未传文件：10001")
    void rejectsMissingFile() {
        assertThatThrownBy(() -> service.ocr(1L, null))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
    }

    @Test
    @DisplayName("空文件：80005 提示手工录入")
    void rejectsEmptyFile() {
        MultipartFile file = new MockMultipartFile("file", "quote.pdf", "application/pdf", new byte[0]);

        assertThatThrownBy(() -> service.ocr(1L, file))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    BizException err = (BizException) e;
                    assertThat(err.getErrorCode()).isEqualTo(ErrorCode.QUOTE_OCR_FAILED);
                    assertThat(err.getMessage()).contains("手工录入");
                });
    }

    @Test
    @DisplayName("扩展名不在白名单：80003")
    void rejectsUnsupportedExtension() {
        MultipartFile file = new MockMultipartFile("file", "quote.docx", "application/octet-stream",
                "abc".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.ocr(1L, file))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                        .isEqualTo(ErrorCode.FILE_TYPE_UNSUPPORTED));
    }

    @Test
    @DisplayName("超过 10MB：80004")
    void rejectsOversizedFile() {
        MultipartFile file = mock(MultipartFile.class);
        when(file.getOriginalFilename()).thenReturn("quote.png");
        when(file.getSize()).thenReturn(10L * 1024 * 1024 + 1);

        assertThatThrownBy(() -> service.ocr(1L, file))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.FILE_TOO_LARGE));
    }

    @Test
    @DisplayName("询价单不存在：10004")
    void rejectsUnknownRfq() {
        MultipartFile file = new MockMultipartFile("file", "quote.png", "image/png", new byte[]{1, 2, 3});
        when(rfqRepository.existsById(99L)).thenReturn(false);

        assertThatThrownBy(() -> service.ocr(99L, file))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
    }

    @Test
    @DisplayName("未配置模型 Key：80005，不启动模型调用")
    void rejectsMissingModelKey() {
        MultipartFile file = new MockMultipartFile("file", "quote.png", "image/png", new byte[]{1, 2, 3});
        when(modelKey.configured()).thenReturn(false);

        assertThatThrownBy(() -> service.ocr(1L, file))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    BizException err = (BizException) e;
                    assertThat(err.getErrorCode()).isEqualTo(ErrorCode.QUOTE_OCR_FAILED);
                    assertThat(err.getMessage()).contains("尚未配置模型 API Key");
                });
        verify(chatClient, never()).prompt();
    }

    // ---------------------------------------------------------------- 模型路径

    @Test
    @DisplayName("PDF 文本层：编码精确命中、供应商按名称对齐、有效日期解析")
    void parsesPdfTextAndMatchesExactCode() {
        stubCatalog();
        stubChatChain();
        when(kbParser.parse(any(), eq("quote.pdf"))).thenReturn("华芯电子 报价单 单价 0.081");
        when(responseSpec.content()).thenReturn("""
                {"supplierName":"深圳市华芯电子有限公司","validUntil":"2027/1/15",
                 "lines":[{"itemCode":"CAP-0402-10UF-25V","itemName":"贴片电容","spec":"0402",
                 "qty":"100","unitPrice":"0.081","remark":""}]}
                """);
        MultipartFile file = new MockMultipartFile("file", "quote.pdf", "application/pdf",
                "pdf".getBytes(StandardCharsets.UTF_8));

        QuoteDraft draft = service.ocr(1L, file);

        assertThat(draft.supplierCode()).isEqualTo(SUPPLIER_CODE);
        assertThat(draft.validUntil()).isEqualTo(LocalDate.of(2027, 1, 15));
        assertThat(draft.lines()).hasSize(1);
        QuoteDraft.Line line = draft.lines().get(0);
        assertThat(line.itemCode()).isEqualTo(CAP_CODE);
        assertThat(line.itemName()).isEqualTo("贴片电容 0402 10UF 25V");
        assertThat(line.unitPrice()).isEqualTo("0.081");
        assertThat(line.qty()).isEqualTo("100");
        assertThat(line.matchConfidence()).isEqualTo(0.95);
        assertThat(draft.confidence()).isEqualTo(0.95);
        assertThat(draft.unmatched()).isEmpty();
        assertThat(draft.needConfirm()).isFalse();
        verify(meter).save(any());
    }

    @Test
    @DisplayName("图片输入：模型输出带 ```json 围栏也能解析；未知物料进 unmatched 并要求确认")
    void stripsFenceAndRoutesUnmatchedLine() {
        stubCatalog();
        stubChatChain();
        when(responseSpec.content()).thenReturn("""
                ```json
                {"supplierName":"深圳市华芯电子有限公司","validUntil":"2027-01-15","lines":[
                  {"itemCode":"CAP-0402-10UF-25V","itemName":"贴片电容","qty":"100","unitPrice":"0.081"},
                  {"itemName":"不锈钢螺丝 M3","spec":"304","qty":"50","unitPrice":"0.5"}
                ]}
                ```
                """);
        MultipartFile file = new MockMultipartFile("file", "quote.png", "image/png", new byte[]{1, 2, 3});

        QuoteDraft draft = service.ocr(1L, file);

        assertThat(draft.lines()).hasSize(1);
        assertThat(draft.unmatched()).hasSize(1);
        assertThat(draft.unmatched().get(0).rawText()).contains("不锈钢螺丝 M3");
        assertThat(draft.unmatched().get(0).reason()).contains("置信度低于阈值");
        assertThat(draft.needConfirm()).isTrue();
        verify(kbParser, never()).parse(any(), anyString());
    }

    @Test
    @DisplayName("名称包含匹配：命中但置信度 0.75，needConfirm=true")
    void matchesByContainsNameWithLowerConfidence() {
        stubCatalog();
        stubChatChain();
        when(responseSpec.content()).thenReturn("""
                {"supplierName":"SUP0001","validUntil":"2027-03-01","lines":[
                  {"itemName":"贴片电容 0402","qty":"100","unitPrice":"0.081"}
                ]}
                """);
        MultipartFile file = new MockMultipartFile("file", "quote.png", "image/png", new byte[]{1});

        QuoteDraft draft = service.ocr(1L, file);

        assertThat(draft.lines()).hasSize(1);
        assertThat(draft.lines().get(0).itemCode()).isEqualTo(CAP_CODE);
        assertThat(draft.lines().get(0).matchConfidence()).isEqualTo(0.75);
        assertThat(draft.needConfirm()).isTrue();
    }

    @Test
    @DisplayName("多个候选并列：不猜，进 unmatched 并说明原因")
    void ambiguousNameIsUnmatched() {
        List<MdmItem> items = new ArrayList<>(baseItems());
        MdmItem duplicateName = item(300L, "RES-0603-4K7", "贴片电阻 0603", "4.7K 1%", "PCS");
        items.add(duplicateName);
        when(itemRepository.findAll()).thenReturn(items);
        when(supplierRepository.findAllByOrderByCodeAsc()).thenReturn(baseSuppliers());
        stubChatChain();
        when(responseSpec.content()).thenReturn("""
                {"supplierName":"深圳市华芯电子有限公司","lines":[
                  {"itemName":"贴片电阻 0603","qty":"10","unitPrice":"0.02"}
                ]}
                """);
        MultipartFile file = new MockMultipartFile("file", "quote.png", "image/png", new byte[]{1});

        QuoteDraft draft = service.ocr(1L, file);

        assertThat(draft.supplierCode()).isEqualTo(SUPPLIER_CODE);
        assertThat(draft.lines()).isEmpty();
        assertThat(draft.unmatched()).hasSize(1);
        assertThat(draft.unmatched().get(0).reason()).contains("多个候选");
    }

    @Test
    @DisplayName("模型两次都失败：80005，记失败日志（90003 码）")
    void throwsOcrFailedAfterTwoAttempts() {
        stubCatalog();
        stubChatChain();
        when(responseSpec.content()).thenThrow(new RuntimeException("bad json"), new RuntimeException("still bad"));
        MultipartFile file = new MockMultipartFile("file", "quote.png", "image/png", new byte[]{1});

        assertThatThrownBy(() -> service.ocr(1L, file))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    BizException err = (BizException) e;
                    assertThat(err.getErrorCode()).isEqualTo(ErrorCode.QUOTE_OCR_FAILED);
                    assertThat(err.getMessage()).contains("请重试或手工录入");
                });

        verify(requestSpec, times(2)).call();
        verify(meter).recordFailure(any(), eq(ErrorCode.AI_PARSE_FAILED.code()), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    @DisplayName("第一次失败第二次成功：重试生效")
    void retriesOnceThenSucceeds() {
        stubCatalog();
        stubChatChain();
        when(responseSpec.content())
                .thenThrow(new RuntimeException("bad json"))
                .thenReturn("""
                        {"supplierName":"深圳市华芯电子有限公司","lines":[
                          {"itemCode":"CAP-0402-10UF-25V","qty":"10","unitPrice":"0.081"}
                        ]}
                        """);
        MultipartFile file = new MockMultipartFile("file", "quote.png", "image/png", new byte[]{1});

        QuoteDraft draft = service.ocr(1L, file);

        assertThat(draft.lines()).hasSize(1);
        verify(requestSpec, times(2)).call();
    }

    @Test
    @DisplayName("模型一行都没认出来：80005 而不是空草稿")
    void throwsWhenNoLinesMatched() {
        stubCatalog();
        stubChatChain();
        when(responseSpec.content()).thenReturn("""
                {"supplierName":"深圳市华芯电子有限公司","lines":[],"remark":"图片模糊无法识别"}
                """);
        MultipartFile file = new MockMultipartFile("file", "quote.png", "image/png", new byte[]{1});

        assertThatThrownBy(() -> service.ocr(1L, file))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    BizException err = (BizException) e;
                    assertThat(err.getErrorCode()).isEqualTo(ErrorCode.QUOTE_OCR_FAILED);
                    assertThat(err.getMessage()).contains("图片模糊无法识别");
                });
    }

    @Test
    @DisplayName("供应商匹配不上：supplierCode 为空并要求确认，行照常返回")
    void unknownSupplierLeavesCodeNull() {
        stubCatalog();
        stubChatChain();
        when(responseSpec.content()).thenReturn("""
                {"supplierName":"不存在的供应商","lines":[
                  {"itemCode":"CAP-0402-10UF-25V","qty":"10","unitPrice":"0.081"}
                ]}
                """);
        MultipartFile file = new MockMultipartFile("file", "quote.png", "image/png", new byte[]{1});

        QuoteDraft draft = service.ocr(1L, file);

        assertThat(draft.supplierCode()).isNull();
        assertThat(draft.lines()).hasSize(1);
        assertThat(draft.needConfirm()).isTrue();
    }

    @Test
    @DisplayName("PDF 文本层解析异常：转成 80005，不暴露成文档模块的 80001")
    void wrapsPdfParseFailureAsOcrFailed() {
        when(modelKey.configured()).thenReturn(true);
        when(kbParser.parse(any(), eq("quote.pdf")))
                .thenThrow(new BizException(ErrorCode.DOC_PARSE_FAILED, "解析失败", null));
        MultipartFile file = new MockMultipartFile("file", "quote.pdf", "application/pdf",
                "pdf".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.ocr(1L, file))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                        .isEqualTo(ErrorCode.QUOTE_OCR_FAILED));
    }

    @Test
    @DisplayName("stripFence 剥围栏与前后废话")
    void stripsFence() {
        assertThat(QuoteOcrService.stripFence("```json\n{\"a\":1}\n```")).isEqualTo("{\"a\":1}");
        assertThat(QuoteOcrService.stripFence("说明文字 {\"a\":1} 结束")).isEqualTo("{\"a\":1}");
    }

    // ---------------------------------------------------------------- 夹具

    private void stubCatalog() {
        lenient().when(itemRepository.findAll()).thenReturn(baseItems());
        lenient().when(supplierRepository.findAllByOrderByCodeAsc()).thenReturn(baseSuppliers());
    }

    private void stubChatChain() {
        when(modelKey.configured()).thenReturn(true);
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(ArgumentMatchers.<Consumer<ChatClient.PromptUserSpec>>any())).thenReturn(requestSpec);
        when(requestSpec.advisors(ArgumentMatchers.<Consumer<ChatClient.AdvisorSpec>>any())).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(responseSpec);
    }

    private static List<MdmItem> baseItems() {
        return new ArrayList<>(List.of(
                item(181L, CAP_CODE, "贴片电容 0402 10UF 25V", "容值10UF 耐压25V 介质X5R 精度±10% 封装0402", "PCS"),
                item(190L, RES_CODE, "贴片电阻 0603", "10K 1%", "PCS")));
    }

    private static MdmItem item(long id, String code, String name, String spec, String unit) {
        MdmItem item = new MdmItem();
        item.setId(id);
        item.setCode(code);
        item.setName(name);
        item.setSpec(spec);
        item.setCategoryCode("ELEC-PAS");
        item.setUnit(unit);
        return item;
    }

    private static List<MdmSupplier> baseSuppliers() {
        MdmSupplier supplier = new MdmSupplier();
        supplier.setCode(SUPPLIER_CODE);
        supplier.setName(SUPPLIER_NAME);
        return List.of(supplier);
    }
}
