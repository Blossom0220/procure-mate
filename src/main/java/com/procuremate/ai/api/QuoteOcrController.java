package com.procuremate.ai.api;

import com.procuremate.ai.api.dto.QuoteDraft;
import com.procuremate.ai.service.QuoteOcrService;
import com.procuremate.common.api.Result;
import com.procuremate.common.security.RequireRole;
import com.procuremate.common.security.Roles;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 报价单识别端点（docs/03 3.6 {@code POST /sourcing/rfqs/{id}/quotes/ocr}，T5.1）。
 *
 * <p>路由在采购域下，但实现在 {@code ai} 包：S1 曾在 {@code SourcingController}
 * 用兜底实现固定返回 80005，S5 起由这里的真实 OCR 替换——路径与权限保持不变
 * （ADMIN / BUYER_MANAGER / BUYER），仓库角色仍然不能识别报价单。
 *
 * <p>只出草稿不落库：用户确认后走既有 {@code POST /sourcing/rfqs/{id}/quotes} 手工录入。
 */
@RestController
@RequestMapping("/api/v1/sourcing/rfqs")
public class QuoteOcrController {

    private final QuoteOcrService quoteOcrService;

    public QuoteOcrController(QuoteOcrService quoteOcrService) {
        this.quoteOcrService = quoteOcrService;
    }

    @PostMapping(value = "/{id}/quotes/ocr", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER, Roles.BUYER})
    public Result<QuoteDraft> ocr(@PathVariable Long id,
                                  @RequestParam(value = "file", required = false) MultipartFile file) {
        return Result.ok(quoteOcrService.ocr(id, file));
    }
}
