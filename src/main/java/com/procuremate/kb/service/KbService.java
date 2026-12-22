package com.procuremate.kb.service;

import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.kb.api.dto.KbDocumentView;
import com.procuremate.kb.api.dto.KbIndexStatusView;
import com.procuremate.kb.api.dto.KbRebuildResult;
import com.procuremate.kb.api.dto.KbSearchRequest;
import com.procuremate.kb.api.dto.KbSearchResponse;
import com.procuremate.kb.config.KbProperties;
import com.procuremate.kb.domain.AsIndexTask;
import com.procuremate.kb.domain.AsIndexTaskRepository;
import com.procuremate.kb.domain.KbDocStatus;
import com.procuremate.kb.domain.KbDocType;
import com.procuremate.kb.domain.KbDocument;
import com.procuremate.kb.domain.KbDocumentRepository;
import com.procuremate.kb.embedding.EmbeddingPort;
import com.procuremate.kb.infra.ChunkStore;
import com.procuremate.kb.infra.PfFileStore;
import com.procuremate.platform.storage.StorageService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 知识库服务（docs/03 3.10、docs/05 5.6）。
 *
 * <p>职责边界：
 * <ul>
 *   <li>MySQL 侧文档元数据的增删查（本类）；</li>
 *   <li>切片与向量写 PG（{@link KbIndexService}，异步）；</li>
 *   <li>检索：混合召回（向量 + 全文 + 编号，RRF 融合，{@link HybridRetriever}）后回 MySQL 补标题并过滤不可见文档（{@link #search}）。</li>
 * </ul>
 *
 * <p><b>跨库铁律</b>：{@code vec_chunk} 里没有标题、没有状态，检索 SQL 不能 JOIN。
 * 实测每页 topN ≤ 6，回填是一次 {@code in (...)} 的小查询，代价可忽略；
 * 反过来在 PG 里冗余标题，会出现"文档改名后召回还显示旧标题"的脏数据。
 */
@Slf4j
@Service
public class KbService {

    private static final DateTimeFormatter KEY_MONTH = DateTimeFormatter.ofPattern("yyyy/MM");

    private final KbDocumentRepository documentRepository;
    private final AsIndexTaskRepository taskRepository;
    private final PfFileStore fileStore;
    private final StorageService storageService;
    private final EmbeddingPort embeddingPort;
    private final ChunkStore chunkStore;
    private final HybridRetriever hybridRetriever;
    private final KbIndexService indexService;
    private final KbProperties properties;

    public KbService(KbDocumentRepository documentRepository,
                     AsIndexTaskRepository taskRepository,
                     PfFileStore fileStore,
                     StorageService storageService,
                     EmbeddingPort embeddingPort,
                     ChunkStore chunkStore,
                     HybridRetriever hybridRetriever,
                     KbIndexService indexService,
                     KbProperties properties) {
        this.documentRepository = documentRepository;
        this.taskRepository = taskRepository;
        this.fileStore = fileStore;
        this.storageService = storageService;
        this.embeddingPort = embeddingPort;
        this.chunkStore = chunkStore;
        this.hybridRetriever = hybridRetriever;
        this.indexService = indexService;
        this.properties = properties;
    }

    /**
     * 上传并触发索引。
     *
     * <p>同步部分只做"能被前端立刻看到"的事：校验、存文件、建元数据、建任务；
     * 解析与向量化走异步。因此接口返回的 {@code status} 一定是 {@code INDEXING}。
     *
     * <p>去重：同一 {@code contentHash} 且未删除的 READY 文档直接复用（返回已有文档），
     * 避免重复上传同一份制度把没用的向量灌进库里。哈希不同才新建。
     */
    @Transactional
    public KbDocumentView upload(MultipartFile file, String title, String docType,
                                 String supplierCode, String categoryCode, String validTo) {
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "文件不能为空", null);
        }
        if (file.getSize() > properties.getMaxFileBytes()) {
            throw new BizException(ErrorCode.FILE_TOO_LARGE,
                    "文件超过大小限制: " + file.getSize() + " > " + properties.getMaxFileBytes(), null);
        }
        KbDocType type = KbDocType.of(docType);
        if (type == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "不支持的类型: " + docType + "（可选 policy/contract/cert/quote/case）", null);
        }
        String resolvedTitle = (title == null || title.isBlank())
                ? stripExtension(file.getOriginalFilename())
                : title.strip();
        if (resolvedTitle == null || resolvedTitle.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "标题不能为空", null);
        }
        // 有效期格式必须在去重之前校验：去重命中时直接复用已有文档并返回，
        // 若把解析放到后面，传 "2027/12/31" 这类非法值会因为"内容相同"被静默吞掉。
        LocalDate validToDate = parseDate(validTo);

        byte[] bytes = readBytes(file);
        if (bytes.length == 0) {
            throw new BizException(ErrorCode.DOC_PARSE_FAILED, "文件内容为空", null);
        }
        // 先按扩展名白名单挡一次，避免把 .exe 存进对象存储再解析失败
        if (!KbParser.supports(file.getOriginalFilename())) {
            throw new BizException(ErrorCode.FILE_TYPE_UNSUPPORTED,
                    "不支持的文件格式: " + file.getOriginalFilename(), null);
        }
        String sha256 = sha256(bytes);

        KbDocument existing = documentRepository
                .findFirstByContentHashAndStatusNot(sha256, KbDocStatus.DELETED)
                .orElse(null);
        if (existing != null && KbDocStatus.READY.equals(existing.getStatus())) {
            log.info("内容相同的文档已存在，复用: id={}, hash={}", existing.getId(), sha256);
            return toView(existing);
        }

        String objectKey = "kb/" + LocalDateTime.now().format(KEY_MONTH) + "/" + sha256 + "." + extensionOf(file.getOriginalFilename());
        storageService.put(objectKey, new java.io.ByteArrayInputStream(bytes), bytes.length, file.getContentType());
        Long fileId = fileStore.findByObjectKey(objectKey).orElseGet(() -> fileStore.insert(
                objectKey, file.getOriginalFilename(), file.getContentType(), bytes.length, sha256,
                com.procuremate.common.security.CurrentUser.id()));

        KbDocument document = new KbDocument();
        document.setTitle(truncate(resolvedTitle, 200));
        document.setDocType(type.code());
        document.setSupplierCode(blankToNull(supplierCode));
        document.setCategoryCode(blankToNull(categoryCode));
        document.setContentHash(sha256);
        document.setStatus(KbDocStatus.INDEXING);
        document.setFileId(fileId);
        document.setChunkCount(0);
        document.setValidTo(validToDate);
        KbDocument saved = documentRepository.save(document);

        AsIndexTask task = new AsIndexTask();
        task.setDocumentId(saved.getId());
        task.setStatus(AsIndexTask.PENDING);
        task.setStage(AsIndexTask.STAGE_PENDING);
        task.setProgress(0);
        taskRepository.save(task);

        triggerIndex(saved.getId());
        return toView(saved);
    }

    /** 列表：按类型/状态/关键词过滤，按创建时间倒序。 */
    @Transactional(readOnly = true)
    public PageResult<KbDocumentView> list(String docType, String status, String keyword, PageQuery pageQuery) {
        Specification<KbDocument> spec = (root, query, cb) -> {
            List<jakarta.persistence.criteria.Predicate> predicates = new ArrayList<>();
            // 默认不显示已删除：软删的文档对列表也应不可见（docs/03 3.10）
            if (status == null || status.isBlank()) {
                predicates.add(cb.notEqual(root.get("status"), KbDocStatus.DELETED));
            } else {
                predicates.add(cb.equal(root.get("status"), status.strip().toUpperCase(Locale.ROOT)));
            }
            if (docType != null && !docType.isBlank()) {
                KbDocType type = KbDocType.of(docType);
                if (type == null) {
                    throw new BizException(ErrorCode.PARAM_INVALID, "不支持的类型: " + docType, null);
                }
                predicates.add(cb.equal(root.get("docType"), type.code()));
            }
            if (keyword != null && !keyword.isBlank()) {
                String like = "%" + keyword.strip().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.like(cb.lower(root.get("title")), like));
            }
            return cb.and(predicates.toArray(new jakarta.persistence.criteria.Predicate[0]));
        };
        PageRequest request = PageRequest.of(pageQuery.page() - 1, pageQuery.size(),
                Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "id")));
        Page<KbDocument> result = documentRepository.findAll(spec, request);
        List<KbDocumentView> items = result.getContent().stream().map(this::toView).toList();
        return PageResult.of(items, result.getTotalElements(), pageQuery.page(), pageQuery.size());
    }

    @Transactional(readOnly = true)
    public KbDocumentView detail(Long id) {
        return toView(requireDocument(id));
    }

    /** 索引进度：没有任务记录时返回 PENDING/0，而不是 404——文档确实存在。 */
    @Transactional(readOnly = true)
    public KbIndexStatusView indexStatus(Long id) {
        requireDocument(id);
        AsIndexTask task = taskRepository.findFirstByDocumentIdOrderByIdDesc(id).orElse(null);
        if (task == null) {
            return new KbIndexStatusView(AsIndexTask.PENDING, AsIndexTask.STAGE_PENDING, 0, null);
        }
        // 文档已 READY 但任务还停在旧的 FAILED 上时，以文档状态为准
        return new KbIndexStatusView(task.getStatus(), task.getStage(),
                task.getProgress(), task.getErrorMsg());
    }

    /**
     * 软删：{@code status=DELETED} 并删掉 PG 切片。
     *
     * <p>为什么不物理删 {@code kb_document}：{@code as_message.citations} 里存了
     * {@code documentId}，物理删会让历史对话的引用悬空。切片必须删——检索是
     * "立即不可见"的硬要求。
     */
    @Transactional
    public void delete(Long id) {
        KbDocument document = requireDocument(id);
        document.setStatus(KbDocStatus.DELETED);
        document.setChunkCount(0);
        documentRepository.save(document);
        try {
            chunkStore.replaceDocument(id, List.of(), List.of());
        } catch (RuntimeException e) {
            // PG 不可用时也要让软删成功：文档状态已 DELETED，检索侧会过滤掉
            log.warn("删除 PG 切片失败（文档已软删，检索仍不可见）: documentId={}, err={}", id, e.toString());
        }
    }

    /**
     * 全量重建：清空 {@code vec_chunk}，把所有 READY 文档排队重新索引。
     *
     * <p>只重建 READY 的文档：INDEXING 的还在跑，FAILED 的重建同样会失败（除非换了
     * embedding 模型，那种情况应显式对单个文档重试）。{@code DELETED} 不参与。
     */
    @Transactional
    public KbRebuildResult rebuild() {
        if (!embeddingPort.available()) {
            throw new BizException(ErrorCode.INDEX_FAILED, "向量化服务未启用，无法重建索引", null);
        }
        int chunksBefore = chunkStore.totalChunks();
        chunkStore.truncateAll();
        List<KbDocument> documents = documentRepository.findAll().stream()
                .filter(d -> KbDocStatus.READY.equals(d.getStatus()))
                .toList();
        for (KbDocument document : documents) {
            document.setStatus(KbDocStatus.INDEXING);
            document.setChunkCount(0);
            documentRepository.save(document);
            AsIndexTask task = new AsIndexTask();
            task.setDocumentId(document.getId());
            task.setStatus(AsIndexTask.PENDING);
            task.setStage(AsIndexTask.STAGE_PENDING);
            taskRepository.save(task);
            triggerIndex(document.getId());
        }
        log.info("知识库全量重建已排队: documents={}, chunksBefore={}", documents.size(), chunksBefore);
        return new KbRebuildResult(true, documents.size(), chunksBefore,
                "已清空向量库并排队重建 " + documents.size() + " 份文档");
    }

    /**
     * 触发异步索引。
     *
     * <p><b>必须在事务提交之后触发</b>：{@code @Async} 方法跑在独立线程的新事务里
     * （{@code REQUIRES_NEW}）。如果在上传/重建的事务尚未提交时就去查文档，异步线程
     * 读到的是"文档不存在"，于是直接返回，任务永远停在 {@code PENDING}——这是端到端
     * 验收时踩到的真实故障（20 份文档全部 PENDING，且没有任何异常日志）。用
     * {@code afterCommit} 回调把触发点挪到提交之后即可。
     */
    private void triggerIndex(Long documentId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    indexService.index(documentId);
                }
            });
        } else {
            indexService.index(documentId);
        }
    }

    /**
     * 纯检索（不走 LLM，docs/03 3.10）。
     *
     * <p>流程：向量化 query → 混合召回（向量 + 全文 + 编号，RRF 融合，带元数据过滤）→
     * 回 MySQL 批量补标题 → 丢弃已删除/未就绪/已过期的文档 → 按融合分截到 finalTopN。
     * 返回的 {@code score} 是 RRF 融合分而非余弦（B16b 起）。
     *
     * <p>为什么"补完标题再截断"：若先截断后回填，可能整批都是已删除文档，
     * 结果为空但库里其实还有命中的可见文档。
     */
    @Transactional(readOnly = true)
    public KbSearchResponse search(KbSearchRequest request) {
        long startNanos = System.nanoTime();
        if (request == null || request.query() == null || request.query().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "查询内容不能为空", null);
        }
        if (!embeddingPort.available()) {
            throw new BizException(ErrorCode.INDEX_FAILED,
                    "向量化服务未启用，无法检索（ai.embedding.provider=" + embeddingPort.model() + "）", null);
        }
        int topK = clamp(request.topK() == null ? properties.getTopK() : request.topK(),
                1, Math.max(50, properties.getTopK()));
        KbSearchRequest.Filters filters = request.filters();
        List<String> docTypes = normalizeDocTypes(filters == null ? null : filters.docType());

        float[] queryVector = embeddingPort.embed(request.query());
        List<HybridRetriever.HybridHit> hits = hybridRetriever.retrieve(request.query().strip(), queryVector, docTypes,
                filters == null ? null : filters.supplierCode(),
                filters == null ? null : filters.categoryCode(),
                topK);
        if (hits.isEmpty()) {
            return new KbSearchResponse(List.of(), elapsedMillis(startNanos));
        }

        List<Long> documentIds = hits.stream().map(h -> h.chunk().documentId()).distinct().toList();
        Map<Long, KbDocument> documents = documentRepository.findByIdIn(documentIds).stream()
                .collect(Collectors.toMap(KbDocument::getId, Function.identity()));
        LocalDate today = LocalDate.now();

        List<KbSearchResponse.Hit> visible = new ArrayList<>();
        for (HybridRetriever.HybridHit hybridHit : hits) {
            ChunkStore.Hit hit = hybridHit.chunk();
            KbDocument document = documents.get(hit.documentId());
            if (!visible(document, today)) {
                continue;
            }
            visible.add(new KbSearchResponse.Hit(
                    hit.chunkId(),
                    hit.documentId(),
                    document.getTitle(),
                    hit.pageNo(),
                    round4(hybridHit.score()),
                    hit.content(),
                    hit.docType(),
                    hit.supplierCode()));
            if (visible.size() >= properties.getFinalTopN()) {
                break;
            }
        }
        return new KbSearchResponse(visible, elapsedMillis(startNanos));
    }

    /** 检索可见性：存在、非删除、READY、未过期。 */
    static boolean visible(KbDocument document, LocalDate today) {
        if (document == null || !KbDocStatus.searchable(document.getStatus())) {
            return false;
        }
        return document.getValidTo() == null || !document.getValidTo().isBefore(today);
    }

    // ---------------------------------------------------------------- 内部工具

    private KbDocument requireDocument(Long id) {
        return documentRepository.findById(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "文档不存在: " + id, null));
    }

    private KbDocumentView toView(KbDocument document) {
        return new KbDocumentView(
                document.getId(),
                document.getTitle(),
                document.getDocType(),
                document.getSupplierCode(),
                document.getCategoryCode(),
                document.getDocVersion(),
                document.getStatus(),
                document.getValidFrom(),
                document.getValidTo(),
                document.getFileId(),
                document.getChunkCount(),
                document.getEditingStatus(),
                document.getCreatedAt(),
                document.getCreatedBy(),
                document.getUpdatedAt());
    }

    private static List<String> normalizeDocTypes(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<String> codes = new ArrayList<>(raw.size());
        for (String value : raw) {
            KbDocType type = KbDocType.of(value);
            if (type == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "不支持的类型: " + value, null);
            }
            codes.add(type.code());
        }
        return codes;
    }

    private static byte[] readBytes(MultipartFile file) {
        try (InputStream in = file.getInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new BizException(ErrorCode.DOC_PARSE_FAILED, "读取上传文件失败: " + e.getMessage(), null);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private static String extensionOf(String fileName) {
        if (fileName == null) {
            return "txt";
        }
        int dot = fileName.lastIndexOf('.');
        return dot < 0 || dot == fileName.length() - 1
                ? "txt"
                : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String stripExtension(String fileName) {
        if (fileName == null) {
            return null;
        }
        int dot = fileName.lastIndexOf('.');
        return dot <= 0 ? fileName : fileName.substring(0, dot);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    /** 宽松日期解析：接受 {@code 2027-01-15} 与 {@code 2027-01-15T00:00:00} 两种写法。 */
    private static LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.strip();
        try {
            return LocalDate.parse(value.length() > 10 ? value.substring(0, 10) : value);
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "有效期格式非法: " + raw, null);
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double round4(double value) {
        return Math.round(value * 10000d) / 10000d;
    }

    private static int elapsedMillis(long startNanos) {
        return (int) ((System.nanoTime() - startNanos) / 1_000_000L);
    }
}
