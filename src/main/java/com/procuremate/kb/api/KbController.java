package com.procuremate.kb.api;

import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.api.Result;
import com.procuremate.common.audit.Audit;
import com.procuremate.common.security.Roles;
import com.procuremate.common.security.RequireRole;
import com.procuremate.kb.api.dto.KbDocumentView;
import com.procuremate.kb.api.dto.KbIndexStatusView;
import com.procuremate.kb.api.dto.KbRebuildResult;
import com.procuremate.kb.api.dto.KbSearchRequest;
import com.procuremate.kb.api.dto.KbSearchResponse;
import com.procuremate.kb.service.KbService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 知识库接口（docs/03 3.10，7 个端点）。
 *
 * <p><b>路径前缀为什么是 {@code /api/v1/kb} 而不是文档里写的 {@code /kb}</b>：
 * 3.x 各节都把 {@code /api/v1} 省略了，实际落地一律带前缀（mdm/pr/sourcing/po/
 * inbound/inventory/settlement 都如此）。{@code /ai} 是历史遗留的裸前缀，
 * 新模块不再跟它。该差异已记入 {@code docs/DECISIONS.md}。
 *
 * <p>权限：
 * <ul>
 *   <li>上传/删除/重建：仅 ADMIN 与 BUYER_MANAGER——知识库是全局共享语料，
 *       BUYER 可以查但不能改，否则一个买家就能把别人引用的制度删掉；</li>
 *   <li>列表/详情/检索：登录即可（与 {@code /ai/chat} 的 KB_QA 场景同权）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/kb")
public class KbController {

    private final KbService kbService;

    public KbController(KbService kbService) {
        this.kbService = kbService;
    }

    /**
     * 上传文档（multipart）。其余字段走 {@code @RequestParam} 而不是 JSON body：
     * multipart 请求里混 JSON 需要额外一个 part 声明 Content-Type，前端联调成本高。
     */
    @PostMapping(value = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER})
    @Audit(action = "KB_UPLOAD", entityType = "KB_DOCUMENT", entityId = "#result.data().id()")
    public Result<KbDocumentView> upload(
            @RequestPart("file") MultipartFile file,
            @RequestParam(value = "title", required = false) String title,
            @RequestParam("docType") String docType,
            @RequestParam(value = "supplierCode", required = false) String supplierCode,
            @RequestParam(value = "categoryCode", required = false) String categoryCode,
            @RequestParam(value = "validTo", required = false) String validTo) {
        return Result.ok(kbService.upload(file, title, docType, supplierCode, categoryCode, validTo));
    }

    @GetMapping("/documents")
    public Result<PageResult<KbDocumentView>> list(
            @RequestParam(required = false) String docType,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") Integer page,
            @RequestParam(defaultValue = "20") Integer size) {
        return Result.ok(kbService.list(docType, status, keyword, PageQuery.of(page, size)));
    }

    @GetMapping("/documents/{id}")
    public Result<KbDocumentView> detail(@PathVariable Long id) {
        return Result.ok(kbService.detail(id));
    }

    @GetMapping("/documents/{id}/index-status")
    public Result<KbIndexStatusView> indexStatus(@PathVariable Long id) {
        return Result.ok(kbService.indexStatus(id));
    }

    /** 软删：{@code status=DELETED} 且清空 PG 切片，检索立即不可见。 */
    @DeleteMapping("/documents/{id}")
    @RequireRole({Roles.ADMIN, Roles.BUYER_MANAGER})
    @Audit(action = "KB_DELETE", entityType = "KB_DOCUMENT", entityId = "#id")
    public Result<Void> delete(@PathVariable Long id) {
        kbService.delete(id);
        return Result.ok();
    }

    /** 全量重建：清空 {@code vec_chunk} 后排队重建，仅 ADMIN。 */
    @PostMapping("/rebuild")
    @RequireRole({Roles.ADMIN})
    @Audit(action = "KB_REBUILD", entityType = "KB_DOCUMENT")
    public Result<KbRebuildResult> rebuild() {
        return Result.ok(kbService.rebuild());
    }

    /** 纯检索，不经过 LLM：给前端做"知识库预览"与端到端断言用。 */
    @PostMapping("/search")
    public Result<KbSearchResponse> search(@RequestBody KbSearchRequest request) {
        return Result.ok(kbService.search(request));
    }
}
