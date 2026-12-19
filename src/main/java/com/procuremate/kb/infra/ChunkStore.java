package com.procuremate.kb.infra;

import com.procuremate.kb.service.KbChunker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

/**
 * PG 向量库读写（{@code vec_chunk}，见 {@code pg/schema-pg.sql}）。
 *
 * <p>三条硬约束（来自 docs/04 4.6 与 docs/06 6.4 注）：
 * <ol>
 *   <li><b>不引入</b> {@code spring-ai-starter-vector-store-pgvector}——它会自动配置
 *       {@code VectorStore} 并依赖 JPA 的 {@code DataSource}，与"MySQL 主 + PG 从"冲突。
 *       这里就一个 {@link JdbcTemplate}，用的是 {@code pgJdbcTemplate} 这个专用 Bean。</li>
 *   <li><b>不做跨库 JOIN</b>：{@code vec_chunk} 里没有标题与状态，检索出 topN 后由
 *       {@code KbService} 拿 {@code document_id} 回 MySQL 批量补一次。</li>
 *   <li><b>PG 挂了不能影响主业务</b>：本类所有方法失败都抛 {@code DataAccessException}，
 *       由 Service 层转 SSE/HTTP 错误，绝不吞成静默空结果——静默的空召回会让
 *       KB_QA 编答案，比报错更糟。</li>
 * </ol>
 *
 * <p>向量距离用余弦距离算子 {@code <=>}，相似度换算 {@code 1 - distance}。
 * 写入时把 {@code float[]} 拼成 {@code '[0.1,0.2,...]'} 再 {@code ::vector} 转换，
 * 这是 pgvector JDBC 免扩展的标准做法。
 */
@Slf4j
@Component
public class ChunkStore {

    /** 三路检索共用的行映射：字段顺序与 {@link #SELECT_COLUMNS} 一致。 */
    private static final RowMapper<Hit> HIT_MAPPER = (rs, rowNum) -> new Hit(
            rs.getLong("id"),
            rs.getLong("document_id"),
            rs.getInt("chunk_index"),
            rs.getString("content"),
            (Integer) rs.getObject("page_no"),
            (Integer) rs.getObject("char_start"),
            (Integer) rs.getObject("char_end"),
            rs.getString("doc_type"),
            rs.getString("supplier_code"),
            rs.getString("category_code"),
            rs.getDouble("score"));

    private final JdbcTemplate pg;

    public ChunkStore(@Qualifier("pgJdbcTemplate") JdbcTemplate pg) {
        this.pg = pg;
    }

    /** 检索命中。{@code score} 为余弦相似度（0–1，越大越像）。 */
    public record Hit(long chunkId, long documentId, int chunkIndex, String content,
                      Integer pageNo, Integer charStart, Integer charEnd,
                      String docType, String supplierCode, String categoryCode, double score) {
    }

    /** 待写入的一个切片。 */
    public record ChunkRow(KbChunker.Chunk chunk, Integer pageNo, String docType,
                           String supplierCode, String categoryCode) {
    }

    /**
     * 全量替换某文档的切片：先删后插。
     *
     * <p>为什么不 MongoDB 式的 {@code on conflict do update}：切片数会变（重新解析正文
     * 可能多一段少一段），按 {@code (document_id, chunk_index)} 唯一键 upsert 会留下
     * 上一版残留的高序号切片。先删是唯一能保证"重建后与正文一致"的做法。
     */
    public void replaceDocument(long documentId, List<ChunkRow> rows, List<float[]> vectors) {
        if (rows.size() != vectors.size()) {
            throw new IllegalArgumentException("切片数与向量数不一致");
        }
        pg.update("delete from vec_chunk where document_id = ?", documentId);
        if (rows.isEmpty()) {
            return;
        }
        List<Object[]> batch = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            ChunkRow row = rows.get(i);
            KbChunker.Chunk chunk = row.chunk();
            batch.add(new Object[]{
                    documentId,
                    chunk.index(),
                    chunk.content(),
                    toVectorLiteral(vectors.get(i)),
                    row.pageNo(),
                    chunk.charStart(),
                    chunk.charEnd(),
                    row.docType(),
                    row.supplierCode(),
                    row.categoryCode()
            });
        }
        pg.batchUpdate("""
                insert into vec_chunk
                  (document_id, chunk_index, content, embedding, page_no, char_start, char_end,
                   doc_type, supplier_code, category_code)
                values (?, ?, ?, ?::vector, ?, ?, ?, ?, ?, ?)
                """, batch);
        log.debug("vec_chunk 写入完成: documentId={}, chunks={}", documentId, batch.size());
    }

    /**
     * 向量召回。
     *
     * @param docTypes  类型过滤，空表示不限
     * @param topK      召回条数
     * @param minScore  相似度下限，低于它直接丢弃
     */
    public List<Hit> search(float[] queryVector, List<String> docTypes, String supplierCode,
                            String categoryCode, int topK, double minScore) {
        StringBuilder sql = new StringBuilder("""
                select id, document_id, chunk_index, content, page_no, char_start, char_end,
                       doc_type, supplier_code, category_code,
                       1 - (embedding <=> ?::vector) as score
                from vec_chunk
                where embedding is not null
                """);
        List<Object> args = new ArrayList<>();
        args.add(toVectorLiteral(queryVector));
        appendMetadataFilters(sql, args, docTypes, supplierCode, categoryCode);
        sql.append(" order by embedding <=> ?::vector limit ?");
        args.add(toVectorLiteral(queryVector));
        args.add(Math.max(1, topK));

        List<Hit> hits = pg.query(sql.toString(), HIT_MAPPER, args.toArray());
        if (minScore <= 0) {
            return hits;
        }
        return hits.stream().filter(h -> h.score() >= minScore).toList();
    }

    /**
     * 全文召回（docs/04 4.6 在线检索步骤 ③）。
     *
     * <p>{@code vec_chunk.tsv} 是 PG 生成列（{@code to_tsvector('simple', content)}），
     * 走 {@code idx_vec_chunk_tsv} GIN 索引。{@code 'simple'} 配置不做词干还原与停用词，
     * 对中文主要按空格/标点切词，连续中文段落命中有限；编号/英文代号类查询由
     * {@link #searchIdentifiers} 精确兜底。{@code score} 为 {@code ts_rank_cd}，
     * 仅用于本路排序，不进入对外响应（对外用 RRF 分）。
     */
    public List<Hit> searchFullText(String query, List<String> docTypes, String supplierCode,
                                    String categoryCode, int topK) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String normalized = query.strip();
        StringBuilder sql = new StringBuilder("""
                select id, document_id, chunk_index, content, page_no, char_start, char_end,
                       doc_type, supplier_code, category_code,
                       ts_rank_cd(tsv, plainto_tsquery('simple', ?)) as score
                from vec_chunk
                where tsv @@ plainto_tsquery('simple', ?)
                """);
        List<Object> args = new ArrayList<>();
        args.add(normalized);
        args.add(normalized);
        appendMetadataFilters(sql, args, docTypes, supplierCode, categoryCode);
        sql.append(" order by score desc, id asc limit ?");
        args.add(Math.max(1, topK));
        return pg.query(sql.toString(), HIT_MAPPER, args.toArray());
    }

    /**
     * 编号精确召回：对查询中抽出的每个编号在 {@code content} 上做大小写不敏感
     * {@code ILIKE}（多个编号 OR），命中分数固定 1.0，仅用于排序占位。
     *
     * <p>LIKE 通配符（{@code %}、{@code _}）与转义符 {@code \} 都先转义并声明
     * {@code ESCAPE '\'}，避免编号里的下划线被当作通配符误命中。
     * 排序按 {@code id} 保底稳定——编号类查询命中很少，不需要像向量那样排序，
     * 真正的顺序由 {@link com.procuremate.kb.service.HybridRetriever} 的 RRF 决定。
     */
    public List<Hit> searchIdentifiers(List<String> identifiers, List<String> docTypes,
                                       String supplierCode, String categoryCode, int topK) {
        if (identifiers == null || identifiers.isEmpty()) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder("""
                select id, document_id, chunk_index, content, page_no, char_start, char_end,
                       doc_type, supplier_code, category_code, 1.0 as score
                from vec_chunk
                where (
                """);
        List<Object> args = new ArrayList<>();
        for (int i = 0; i < identifiers.size(); i++) {
            if (i > 0) {
                sql.append(" or ");
            }
            sql.append("content ilike ? escape '\\'");
            args.add("%" + escapeLike(identifiers.get(i)) + "%");
        }
        sql.append(")");
        appendMetadataFilters(sql, args, docTypes, supplierCode, categoryCode);
        sql.append(" order by id asc limit ?");
        args.add(Math.max(1, topK));
        return pg.query(sql.toString(), HIT_MAPPER, args.toArray());
    }

    /** 文档当前切片数：重建后与 {@code kb_document.chunk_count} 对账用。 */
    public int countByDocument(long documentId) {
        Integer count = pg.queryForObject(
                "select count(*) from vec_chunk where document_id = ?", Integer.class, documentId);
        return count == null ? 0 : count;
    }

    /** 全量重建前置动作：清空向量表（docs/03 3.10 {@code POST /kb/rebuild}）。 */
    public void truncateAll() {
        pg.update("truncate table vec_chunk restart identity");
        log.info("vec_chunk 已清空，等待全量重建");
    }

    /** 全部待重建的文档 id：从 MySQL 取已完成过索引的文档，逐个重新切片。 */
    public int totalChunks() {
        Integer count = pg.queryForObject("select count(*) from vec_chunk", Integer.class);
        return count == null ? 0 : count;
    }

    /** {@code float[]} → pgvector 字面量 {@code [0.1,0.2,...]}。 */
    static String toVectorLiteral(float[] vector) {
        StringJoiner joiner = new StringJoiner(",", "[", "]");
        for (float value : vector) {
            // 用 Float.toString 保证可回读；NaN/Infinity 会让 ::vector 报错，先兜成 0
            joiner.add(Float.isFinite(value) ? Float.toString(value) : "0");
        }
        return joiner.toString();
    }

    /** 转义 ILIKE 模式中的通配符与转义符本身（配合 {@code ESCAPE '\'}）。 */
    static String escapeLike(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    /**
     * 追加元数据过滤条件。不用 {@code = any(?::text[])}：JdbcTemplate 传数组要先
     * createArrayOf，多一层裸 JDBC；类型枚举只有 5 个，拼占位符更直观且没有注入面
     * （占位符个数固定由集合大小决定）。
     */
    private static void appendMetadataFilters(StringBuilder sql, List<Object> args,
                                              List<String> docTypes, String supplierCode,
                                              String categoryCode) {
        if (docTypes != null && !docTypes.isEmpty()) {
            sql.append(" and doc_type in (").append(placeholders(docTypes.size())).append(")");
            args.addAll(docTypes);
        }
        if (supplierCode != null && !supplierCode.isBlank()) {
            sql.append(" and supplier_code = ?");
            args.add(supplierCode.strip());
        }
        if (categoryCode != null && !categoryCode.isBlank()) {
            sql.append(" and category_code = ?");
            args.add(categoryCode.strip());
        }
    }

    private static String placeholders(int count) {
        StringJoiner joiner = new StringJoiner(",");
        for (int i = 0; i < count; i++) {
            joiner.add("?");
        }
        return joiner.toString();
    }
}
