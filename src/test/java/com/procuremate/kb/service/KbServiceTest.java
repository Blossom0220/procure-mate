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
import com.procuremate.kb.domain.KbDocument;
import com.procuremate.kb.domain.KbDocumentRepository;
import com.procuremate.kb.embedding.EmbeddingPort;
import com.procuremate.kb.infra.ChunkStore;
import com.procuremate.kb.infra.PfFileStore;
import com.procuremate.platform.storage.StorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 知识库服务单测（docs/03 3.10、docs/05 5.6）。
 *
 * <p>覆盖三组行为：
 * <ol>
 *   <li><b>上传入口的四种拒绝</b>（空文件/超限/类型非法/格式不支持）——这些错了
 *       会让脏文件进对象存储，事后再清成本很高；</li>
 *   <li><b>检索的可见性过滤</b>——已删除、未就绪、已过期的文档必须被丢弃，
 *       这是"软删后检索立即不可见"的唯一实现点；</li>
 *   <li><b>重建只排队 READY 文档</b>——把 FAILED 的也排进去只会重复失败。</li>
 * </ol>
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class KbServiceTest {

    @Mock
    private KbDocumentRepository documentRepository;
    @Mock
    private AsIndexTaskRepository taskRepository;
    @Mock
    private PfFileStore fileStore;
    @Mock
    private StorageService storageService;
    @Mock
    private EmbeddingPort embeddingPort;
    @Mock
    private ChunkStore chunkStore;
    @Mock
    private HybridRetriever hybridRetriever;
    @Mock
    private KbIndexService indexService;

    private KbProperties properties;
    private KbService service;

    @BeforeEach
    void setUp() {
        properties = new KbProperties();
        properties.setTopK(20);
        properties.setFinalTopN(6);
        properties.setSimilarityThreshold(0.15);
        service = new KbService(documentRepository, taskRepository, fileStore, storageService,
                embeddingPort, chunkStore, hybridRetriever, indexService, properties);
    }

    // ------------------------------------------------------------ 上传

    @Test
    @DisplayName("空文件被拒绝（10001）")
    void uploadRejectsEmptyFile() {
        MockMultipartFile file = new MockMultipartFile("file", "policy.txt", "text/plain", new byte[0]);

        assertThatThrownBy(() -> service.upload(file, "制度", "policy", null, null, null))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
    }

    @Test
    @DisplayName("超过大小限制被拒绝（80004），且不写对象存储")
    void uploadRejectsOversizeFile() {
        properties.setMaxFileBytes(16);
        MockMultipartFile file = new MockMultipartFile("file", "policy.txt", "text/plain",
                "这是一段超过十六字节的中文正文内容".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.upload(file, "制度", "policy", null, null, null))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.FILE_TOO_LARGE));
        verify(storageService, never()).put(anyString(), any(), anyLong(), anyString());
    }

    @Test
    @DisplayName("未知文档类型被拒绝（10001）")
    void uploadRejectsUnknownDocType() {
        MockMultipartFile file = sampleFile("policy.txt", "第一条 为规范采购行为，制定本办法。");

        assertThatThrownBy(() -> service.upload(file, "制度", "unknown", null, null, null))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
    }

    @Test
    @DisplayName("不支持的扩展名被拒绝（80003），不解析也不存储")
    void uploadRejectsUnsupportedExtension() {
        MockMultipartFile file = new MockMultipartFile("file", "virus.exe", "application/octet-stream",
                new byte[]{1, 2, 3});

        assertThatThrownBy(() -> service.upload(file, "病毒", "policy", null, null, null))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.FILE_TYPE_UNSUPPORTED));
        verify(storageService, never()).put(anyString(), any(), anyLong(), anyString());
    }

    @Test
    @DisplayName("标题为空时回退到文件名（去掉扩展名）")
    void uploadFallsBackToFileNameAsTitle() {
        MockMultipartFile file = sampleFile("采购管理办法.txt", "第一条 为规范采购行为，制定本办法。");
        stubNewDocumentFlow();

        KbDocumentView view = service.upload(file, "  ", "policy", null, null, null);

        assertThat(view.title()).isEqualTo("采购管理办法");
        assertThat(view.status()).isEqualTo(KbDocStatus.INDEXING);
        assertThat(view.docType()).isEqualTo("policy");
        verify(indexService).index(anyLong());
    }

    @Test
    @DisplayName("同内容且已 READY 的文档直接复用，不重复上传与索引")
    void uploadReusesReadyDocumentWithSameHash() {
        MockMultipartFile file = sampleFile("采购管理办法.txt", "第一条 为规范采购行为，制定本办法。");
        KbDocument existing = document(7L, KbDocStatus.READY);
        existing.setDocType("policy");
        when(documentRepository.findFirstByContentHashAndStatusNot(anyString(), eq(KbDocStatus.DELETED)))
                .thenReturn(Optional.of(existing));

        KbDocumentView view = service.upload(file, "采购管理办法", "policy", null, null, null);

        assertThat(view.id()).isEqualTo(7L);
        assertThat(view.status()).isEqualTo(KbDocStatus.READY);
        verify(storageService, never()).put(anyString(), any(), anyLong(), anyString());
        verify(indexService, never()).index(anyLong());
    }

    @Test
    @DisplayName("上传成功：落对象存储、建文件记录、排队索引")
    void uploadStoresFileAndQueuesIndex() {
        MockMultipartFile file = sampleFile("合同.txt", "第一条 供方应按约定时间交付合格货物。");
        stubNewDocumentFlow();

        KbDocumentView view = service.upload(file, "框架合同", "contract", "SUP0001", "MRO", "2027-12-31");

        assertThat(view.status()).isEqualTo(KbDocStatus.INDEXING);
        assertThat(view.supplierCode()).isEqualTo("SUP0001");
        assertThat(view.categoryCode()).isEqualTo("MRO");
        assertThat(view.validTo()).isEqualTo(LocalDate.of(2027, 12, 31));
        verify(storageService).put(anyString(), any(), anyLong(), anyString());
        verify(taskRepository).save(any(AsIndexTask.class));
        verify(indexService).index(anyLong());
    }

    @Test
    @DisplayName("有效期格式非法被拒绝（10001）")
    void uploadRejectsBadValidTo() {
        MockMultipartFile file = sampleFile("合同.txt", "第一条 供方应按约定时间交付合格货物。");
        stubNewDocumentFlow();

        assertThatThrownBy(() -> service.upload(file, "框架合同", "contract", null, null, "2027/12/31"))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
    }

    // ------------------------------------------------------------ 查询

    @Test
    @DisplayName("详情不存在返回 10004")
    void detailNotFound() {
        when(documentRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.detail(99L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
    }

    @Test
    @DisplayName("没有索引任务时进度返回 PENDING/0，而不是 404")
    void indexStatusWithoutTaskReturnsPending() {
        when(documentRepository.findById(3L)).thenReturn(Optional.of(document(3L, KbDocStatus.INDEXING)));
        when(taskRepository.findFirstByDocumentIdOrderByIdDesc(3L)).thenReturn(Optional.empty());

        KbIndexStatusView view = service.indexStatus(3L);

        assertThat(view.status()).isEqualTo(AsIndexTask.PENDING);
        assertThat(view.stage()).isEqualTo(AsIndexTask.STAGE_PENDING);
        assertThat(view.progress()).isZero();
    }

    // ------------------------------------------------------------ 删除 / 重建

    @Test
    @DisplayName("删除为软删：状态置 DELETED 并清空 PG 切片")
    void deleteSoftDeletesAndClearsChunks() {
        KbDocument document = document(5L, KbDocStatus.READY);
        document.setChunkCount(12);
        when(documentRepository.findById(5L)).thenReturn(Optional.of(document));
        when(documentRepository.save(any(KbDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        service.delete(5L);

        assertThat(document.getStatus()).isEqualTo(KbDocStatus.DELETED);
        assertThat(document.getChunkCount()).isZero();
        verify(chunkStore).replaceDocument(eq(5L), eq(List.<ChunkStore.ChunkRow>of()), eq(List.<float[]>of()));
    }

    @Test
    @DisplayName("PG 清切片失败不影响软删（检索侧仍会过滤）")
    void deleteToleratesChunkStoreFailure() {
        KbDocument document = document(6L, KbDocStatus.READY);
        when(documentRepository.findById(6L)).thenReturn(Optional.of(document));
        when(documentRepository.save(any(KbDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        doThrow(new IllegalStateException("pg down"))
                .when(chunkStore).replaceDocument(anyLong(), anyList(), anyList());

        service.delete(6L);

        assertThat(document.getStatus()).isEqualTo(KbDocStatus.DELETED);
    }

    @Test
    @DisplayName("重建只排队 READY 文档，并先清空向量表")
    void rebuildRequeuesOnlyReadyDocuments() {
        when(embeddingPort.available()).thenReturn(true);
        when(chunkStore.totalChunks()).thenReturn(40);
        KbDocument ready = document(1L, KbDocStatus.READY);
        KbDocument failed = document(2L, KbDocStatus.FAILED);
        KbDocument indexing = document(3L, KbDocStatus.INDEXING);
        when(documentRepository.findAll()).thenReturn(List.of(ready, failed, indexing));
        when(documentRepository.save(any(KbDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        KbRebuildResult result = service.rebuild();

        assertThat(result.documents()).isEqualTo(1);
        assertThat(result.chunksBefore()).isEqualTo(40);
        verify(chunkStore).truncateAll();
        verify(indexService).index(eq(1L));
        verify(indexService, never()).index(eq(2L));
        verify(indexService, never()).index(eq(3L));
        assertThat(ready.getStatus()).isEqualTo(KbDocStatus.INDEXING);
    }

    @Test
    @DisplayName("向量化不可用时重建返回 80002")
    void rebuildRequiresEmbedding() {
        when(embeddingPort.available()).thenReturn(false);
        when(embeddingPort.model()).thenReturn("disabled");

        assertThatThrownBy(() -> service.rebuild())
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.INDEX_FAILED));
        verify(chunkStore, never()).truncateAll();
    }

    // ------------------------------------------------------------ 检索

    @Test
    @DisplayName("空查询被拒绝（10001）")
    void searchRejectsBlankQuery() {
        assertThatThrownBy(() -> service.search(new KbSearchRequest("  ", null, null)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
    }

    @Test
    @DisplayName("向量化不可用时检索返回 80002，而不是静默空结果")
    void searchRequiresEmbedding() {
        when(embeddingPort.available()).thenReturn(false);
        when(embeddingPort.model()).thenReturn("disabled");

        assertThatThrownBy(() -> service.search(new KbSearchRequest("质量异议期", null, null)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.INDEX_FAILED));
    }

    @Test
    @DisplayName("无命中返回空列表")
    void searchReturnsEmptyWhenNoHits() {
        when(embeddingPort.available()).thenReturn(true);
        when(embeddingPort.embed(anyString())).thenReturn(vector());
        when(hybridRetriever.retrieve(anyString(), any(), anyList(), isNull(), isNull(), anyInt()))
                .thenReturn(List.of());

        KbSearchResponse response = service.search(new KbSearchRequest("质量异议期", null, null));

        assertThat(response.hits()).isEmpty();
    }

    @Test
    @DisplayName("检索丢弃已删除、未就绪与已过期文档，并回填标题")
    void searchFiltersInvisibleDocumentsAndFillsTitle() {
        when(embeddingPort.available()).thenReturn(true);
        when(embeddingPort.embed(anyString())).thenReturn(vector());
        KbDocument ready = document(1L, KbDocStatus.READY);
        ready.setTitle("采购管理办法");
        KbDocument deleted = document(2L, KbDocStatus.DELETED);
        KbDocument indexing = document(3L, KbDocStatus.INDEXING);
        KbDocument expired = document(4L, KbDocStatus.READY);
        expired.setValidTo(LocalDate.now().minusDays(1));
        when(hybridRetriever.retrieve(anyString(), any(), anyList(), isNull(), isNull(), anyInt()))
                .thenReturn(List.of(
                        hybridHit(11L, 1L, 0.91, 0.0328),
                        hybridHit(21L, 2L, 0.90, 0.0323),
                        hybridHit(31L, 3L, 0.89, 0.0317),
                        hybridHit(41L, 4L, 0.88, 0.0313)));
        when(documentRepository.findByIdIn(List.of(1L, 2L, 3L, 4L)))
                .thenReturn(List.of(ready, deleted, indexing, expired));

        KbSearchResponse response = service.search(new KbSearchRequest("质量异议期", 6, null));

        assertThat(response.hits()).hasSize(1);
        assertThat(response.hits().get(0).documentId()).isEqualTo(1L);
        assertThat(response.hits().get(0).title()).isEqualTo("采购管理办法");
        assertThat(response.hits().get(0).score()).isEqualTo(0.0328);
    }

    @Test
    @DisplayName("topK 被夹到 50，避免客户端要 1000 条拖垮一次查询")
    void searchClampsTopK() {
        when(embeddingPort.available()).thenReturn(true);
        when(embeddingPort.embed(anyString())).thenReturn(vector());
        when(hybridRetriever.retrieve(anyString(), any(), anyList(), isNull(), isNull(), anyInt()))
                .thenReturn(List.of());

        service.search(new KbSearchRequest("违约金", 1000, null));

        ArgumentCaptor<Integer> topK = ArgumentCaptor.forClass(Integer.class);
        verify(hybridRetriever).retrieve(eq("违约金"), any(), anyList(), isNull(), isNull(), topK.capture());
        assertThat(topK.getValue()).isEqualTo(50);
    }

    @Test
    @DisplayName("混合召回透传元数据过滤与默认 topK")
    void searchPassesFiltersToHybridRetriever() {
        when(embeddingPort.available()).thenReturn(true);
        when(embeddingPort.embed(anyString())).thenReturn(vector());
        when(hybridRetriever.retrieve(anyString(), any(), anyList(), any(), any(), anyInt()))
                .thenReturn(List.of());

        service.search(new KbSearchRequest("质量异议期", null,
                new KbSearchRequest.Filters(List.of("contract", "policy"), "SUP0001", "MRO")));

        verify(hybridRetriever).retrieve(eq("质量异议期"), any(),
                eq(List.of("contract", "policy")), eq("SUP0001"), eq("MRO"), eq(20));
    }

    @Test
    @DisplayName("融合召回按 RRF 顺序保留，最终截到 finalTopN")
    void searchKeepsHybridOrderAndTruncatesToFinalTopN() {
        when(embeddingPort.available()).thenReturn(true);
        when(embeddingPort.embed(anyString())).thenReturn(vector());
        List<HybridRetriever.HybridHit> fused = new ArrayList<>();
        List<KbDocument> documents = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            fused.add(hybridHit(i, i, 0.5, 0.10 - i * 0.001));
            documents.add(document((long) i, KbDocStatus.READY));
        }
        when(hybridRetriever.retrieve(anyString(), any(), anyList(), isNull(), isNull(), anyInt()))
                .thenReturn(fused);
        when(documentRepository.findByIdIn(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L)))
                .thenReturn(documents);

        KbSearchResponse response = service.search(new KbSearchRequest("违约金", 6, null));

        assertThat(response.hits()).hasSize(6);
        assertThat(response.hits().get(0).chunkId()).isEqualTo(1L);
        assertThat(response.hits().get(0).score()).isEqualTo(0.099);
        assertThat(response.hits().get(5).chunkId()).isEqualTo(6L);
    }

    @Test
    @DisplayName("类型过滤传未知值时 400（10001）")
    void searchRejectsUnknownDocTypeInFilters() {
        when(embeddingPort.available()).thenReturn(true);

        KbSearchRequest request = new KbSearchRequest("违约金", 6,
                new KbSearchRequest.Filters(List.of("no-such-type"), null, null));

        assertThatThrownBy(() -> service.search(request))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
    }

    @Test
    @DisplayName("列表按日期倒序分页，默认排除已删除")
    void listReturnsPage() {
        when(documentRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(
                        List.of(document(1L, KbDocStatus.READY))));

        PageResult<KbDocumentView> page = service.list(null, null, null, PageQuery.of(1, 20));

        assertThat(page.items()).hasSize(1);
        assertThat(page.page()).isEqualTo(1);
    }

    // ------------------------------------------------------------ 夹具

    private static MockMultipartFile sampleFile(String name, String content) {
        return new MockMultipartFile("file", name, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    /** 走通"新建文档"的通路：无同哈希文档、文件记录新建、保存回填 id。 */
    private void stubNewDocumentFlow() {
        when(documentRepository.findFirstByContentHashAndStatusNot(anyString(), eq(KbDocStatus.DELETED)))
                .thenReturn(Optional.empty());
        when(storageService.put(anyString(), any(), anyLong(), anyString())).thenReturn("ignored");
        when(fileStore.findByObjectKey(anyString())).thenReturn(Optional.empty());
        when(fileStore.insert(anyString(), anyString(), anyString(), anyLong(), anyString(), anyLong()))
                .thenReturn(99L);
        when(documentRepository.save(any(KbDocument.class))).thenAnswer(inv -> {
            KbDocument document = inv.getArgument(0);
            if (document.getId() == null) {
                document.setId(1L);
            }
            return document;
        });
        when(taskRepository.save(any(AsIndexTask.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private static KbDocument document(Long id, String status) {
        KbDocument document = new KbDocument();
        document.setId(id);
        document.setTitle("文档" + id);
        document.setDocType("policy");
        document.setContentHash("hash-" + id);
        document.setStatus(status);
        document.setChunkCount(3);
        document.setDocVersion(1);
        document.setEditingStatus("IDLE");
        return document;
    }

    private static ChunkStore.Hit hit(long chunkId, long documentId, double score) {
        return new ChunkStore.Hit(chunkId, documentId, 0, "正文内容" + chunkId,
                null, 0, 10, "policy", null, null, score);
    }

    private static HybridRetriever.HybridHit hybridHit(long chunkId, long documentId, double chunkScore, double rrf) {
        return new HybridRetriever.HybridHit(hit(chunkId, documentId, chunkScore), 1, null, null, rrf);
    }

    private static float[] vector() {
        float[] vector = new float[8];
        vector[0] = 1.0f;
        return vector;
    }
}
