package com.procuremate.kb.service;

import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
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
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 异步索引流水线（docs/05 5.6、docs/04 4.6「索引（离线）」）。
 *
 * <p>五个阶段与 {@code as_index_task.stage} 一一对应：
 * {@code PARSING → CHUNKING → EMBEDDING → DONE}。每阶段都把进度写库，
 * 前端轮询 {@code /kb/documents/{id}/index-status} 即可。
 *
 * <p><b>为什么不放在 {@link KbService} 里加 {@code @Async}</b>：同类内部
 * {@code this.index(...)} 不走代理，{@code @Async} 直接失效——这是 Spring AOP
 * 最常见的坑，独立成 Bean 是最稳的写法。
 *
 * <p><b>失败语义</b>：异步方法里抛出的异常没人接，必须自己兜住并落
 * {@code FAILED + errorMsg}；不能让一次索引失败把线程池的默认异常处理器打爆。
 */
@Slf4j
@Service
public class KbIndexService {

    private final KbDocumentRepository documentRepository;
    private final AsIndexTaskRepository taskRepository;
    private final PfFileStore fileStore;
    private final StorageService storageService;
    private final KbParser parser;
    private final EmbeddingPort embeddingPort;
    private final ChunkStore chunkStore;

    public KbIndexService(KbDocumentRepository documentRepository,
                          AsIndexTaskRepository taskRepository,
                          PfFileStore fileStore,
                          StorageService storageService,
                          KbParser parser,
                          EmbeddingPort embeddingPort,
                          ChunkStore chunkStore) {
        this.documentRepository = documentRepository;
        this.taskRepository = taskRepository;
        this.fileStore = fileStore;
        this.storageService = storageService;
        this.parser = parser;
        this.embeddingPort = embeddingPort;
        this.chunkStore = chunkStore;
    }

    /**
     * 索引一份文档。
     *
     * <p>{@code @Async} + {@link Propagation#REQUIRES_NEW}：调用方（上传接口）已经
     * 提交了元数据事务，索引必须自己开事务，否则 {@code RUNNING} 状态在前端轮询时
     * 永远看不到（被外层事务隔离）。
     */
    @Async
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void index(Long documentId) {
        KbDocument document = documentRepository.findById(documentId).orElse(null);
        if (document == null) {
            log.warn("索引任务找不到文档，跳过: documentId={}", documentId);
            return;
        }
        AsIndexTask task = taskRepository.findFirstByDocumentIdOrderByIdDesc(documentId)
                .orElseGet(() -> {
                    AsIndexTask created = new AsIndexTask();
                    created.setDocumentId(documentId);
                    return created;
                });
        task.setStatus(AsIndexTask.RUNNING);
        task.setStage(AsIndexTask.STAGE_PARSING);
        task.setProgress(10);
        task.setErrorMsg(null);
        taskRepository.save(task);
        try {
            if (!embeddingPort.available()) {
                throw new BizException(ErrorCode.INDEX_FAILED,
                        "向量化服务未启用，无法建立索引（ai.embedding.provider=" + embeddingPort.model() + "）", null);
            }
            String text = parse(document);
            if (text == null || text.isBlank()) {
                throw new BizException(ErrorCode.DOC_PARSE_FAILED, "文档解析结果为空", null);
            }
            task.setStage(AsIndexTask.STAGE_CHUNKING);
            task.setProgress(30);
            taskRepository.save(task);

            KbDocType type = KbDocType.of(document.getDocType());
            List<KbChunker.Chunk> chunks = KbChunker.split(text, type);
            if (chunks.isEmpty()) {
                throw new BizException(ErrorCode.DOC_PARSE_FAILED, "文档切片结果为空", null);
            }

            task.setStage(AsIndexTask.STAGE_EMBEDDING);
            task.setProgress(50);
            taskRepository.save(task);

            List<float[]> vectors = embedInBatches(chunks, task);

            List<ChunkStore.ChunkRow> rows = new ArrayList<>(chunks.size());
            for (KbChunker.Chunk chunk : chunks) {
                rows.add(new ChunkStore.ChunkRow(chunk, null, document.getDocType(),
                        document.getSupplierCode(), document.getCategoryCode()));
            }
            chunkStore.replaceDocument(documentId, rows, vectors);

            document.setStatus(KbDocStatus.READY);
            document.setChunkCount(chunks.size());
            documentRepository.save(document);

            task.setStatus(AsIndexTask.SUCCESS);
            task.setStage(AsIndexTask.STAGE_DONE);
            task.setProgress(100);
            taskRepository.save(task);
            log.info("文档索引完成: documentId={}, type={}, chunks={}", documentId, document.getDocType(), chunks.size());
        } catch (RuntimeException e) {
            String message = e instanceof BizException biz ? biz.getMessage() : String.valueOf(e);
            log.warn("文档索引失败: documentId={}, err={}", documentId, message);
            document.setStatus(KbDocStatus.FAILED);
            documentRepository.save(document);
            task.setStatus(AsIndexTask.FAILED);
            task.setErrorMsg(truncate(message, 1000));
            taskRepository.save(task);
        }
    }

    /** 重新解析正文：只有 {@code file_id} 可用时回 MinIO 拉原文件。 */
    private String parse(KbDocument document) {
        Long fileId = document.getFileId();
        if (fileId == null) {
            throw new BizException(ErrorCode.DOC_PARSE_FAILED,
                    "文档没有关联文件，无法解析（fileId 为空）", null);
        }
        PfFileStore.FileMeta meta = fileStore.find(fileId);
        if (meta == null) {
            throw new BizException(ErrorCode.DOC_PARSE_FAILED, "关联文件记录不存在: fileId=" + fileId, null);
        }
        try (InputStream in = storageService.get(meta.objectKey())) {
            byte[] bytes = in.readAllBytes();
            return parser.parse(bytes, meta.fileName());
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.DOC_PARSE_FAILED,
                    "读取原始文件失败: " + e.getMessage(), null);
        }
    }

    /**
     * 按批向量化并推进进度。
     *
     * <p>分批不是性能优化而是**进度可观测性**要求：一次 embed 几百个切片，
     * 前端进度条会卡在 50% 直到全部完成，运维无法区分"在跑"和"卡死"。
     */
    private List<float[]> embedInBatches(List<KbChunker.Chunk> chunks, AsIndexTask task) {
        List<float[]> vectors = new ArrayList<>(chunks.size());
        int batchSize = 10;
        for (int start = 0; start < chunks.size(); start += batchSize) {
            List<KbChunker.Chunk> batch = chunks.subList(start, Math.min(start + batchSize, chunks.size()));
            List<String> texts = batch.stream().map(KbChunker.Chunk::content).toList();
            vectors.addAll(embeddingPort.embedAll(texts));
            int done = vectors.size();
            int progress = 50 + (int) Math.round(45.0 * done / chunks.size());
            task.setProgress(Math.min(95, progress));
            taskRepository.save(task);
        }
        return vectors;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

}
