package com.procuremate.ai.infra;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

/**
 * 物料向量库读写（{@code vec_item}，见 {@code pg/schema-pg.sql}）。
 *
 * <p>和 {@code kb.infra.ChunkStore} 是同一套约束：不引入 pgvector 的 Spring AI 自动配置、
 * 不做跨库 JOIN、PG 挂了只影响去重功能（本类只抛 {@code DataAccessException}，由
 * {@code ItemDedupeService} 转成"降级为纯字面相似度"的结果）。
 *
 * <p>为什么单独建 {@code vec_item} 而不是复用 {@code vec_chunk}：两者生命周期完全不同——
 * 切片随文档重建被整体删除，物料向量只在主数据变更时增量更新，混在一张表里重建文档
 * 就会把物料向量一起删掉。
 *
 * <p>向量由写入方负责 L2 归一化（见 {@code EmbeddingPort} 约定），因此余弦相似度
 * 等于点积，SQL 里仍用 {@code <=>} 距离算子换算 {@code 1 - distance}，与 {@code vec_chunk} 口径一致。
 */
@Slf4j
@Component
public class ItemVectorStore {

    private final JdbcTemplate pg;

    public ItemVectorStore(@Qualifier("pgJdbcTemplate") JdbcTemplate pg) {
        this.pg = pg;
    }

    /** 命中：{@code similarity} 为余弦相似度（越大越像，已截断到 [0,1]）。 */
    public record Hit(long itemId, double similarity) {
    }

    /** 待写入的一行。 */
    public record Row(long itemId, float[] embedding) {
    }

    /** 当前已向量化的物料条数。 */
    public int count() {
        Integer value = pg.queryForObject("select count(*) from vec_item", Integer.class);
        return value == null ? 0 : value;
    }

    /** 清空全部物料向量；重建前调用，避免下架物料残留。 */
    public void clear() {
        pg.update("delete from vec_item");
    }

    /**
     * 批量 upsert。
     *
     * <p>用 {@code on conflict} 而不是"先删后插"：物料是点更新（改个单价不影响向量，
     * 改规格才重算），逐条覆盖比全表重建便宜得多；主数据被删的行由
     * {@link #deleteMissing(List)} 单独收口。
     */
    public void upsertAll(List<Row> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        List<Object[]> batch = new ArrayList<>(rows.size());
        for (Row row : rows) {
            batch.add(new Object[]{row.itemId(), toVectorLiteral(row.embedding())});
        }
        pg.batchUpdate("""
                insert into vec_item (item_id, embedding, updated_at)
                values (?, ?::vector, now())
                on conflict (item_id) do update
                   set embedding = excluded.embedding,
                       updated_at = excluded.updated_at
                """, batch);
    }

    /**
     * 删除不在给定集合里的向量。
     *
     * <p>用临时表而不是 {@code not in (?,?,...)}：物料是 200 条量级，将来可能上万，
     * 拼几千个占位符会撞 JDBC 参数上限。临时表在事务内即用即删。
     */
    public int deleteMissing(List<Long> keepIds) {
        pg.update("create temp table if not exists tmp_item_keep (item_id bigint primary key) on commit drop");
        pg.update("truncate tmp_item_keep");
        if (!keepIds.isEmpty()) {
            List<Object[]> rows = new ArrayList<>(keepIds.size());
            for (Long id : keepIds) {
                rows.add(new Object[]{id});
            }
            pg.batchUpdate("insert into tmp_item_keep (item_id) values (?)", rows);
        }
        return pg.update("delete from vec_item where item_id not in (select item_id from tmp_item_keep)");
    }

    /** 向量召回 topK。 */
    public List<Hit> search(float[] queryVector, int topK) {
        String literal = toVectorLiteral(queryVector);
        RowMapper<Hit> mapper = (rs, rowNum) -> {
            double score = rs.getDouble("score");
            // 浮点误差可能让完全相同的向量算出 1.0000001，展示与阈值判断都统一截断。
            return new Hit(rs.getLong("item_id"), Math.max(0.0, Math.min(1.0, score)));
        };
        return pg.query("""
                select item_id, 1 - (embedding <=> ?::vector) as score
                from vec_item
                where embedding is not null
                order by embedding <=> ?::vector
                limit ?
                """, mapper, literal, literal, topK);
    }

    /**
     * {@code float[]} → {@code '[0.1,0.2,...]'}。
     *
     * <p>pgvector 的 JDBC 扩展不在依赖里，标准做法就是拼字面量再 {@code ::vector}。
     * 用 {@code Float.toString} 而非 {@code %.4f}：截断会改变归一化长度，余弦相似度
     * 会出现"同一物料相似度不是 1.0"的怪现象。
     */
    static String toVectorLiteral(float[] vector) {
        StringJoiner joiner = new StringJoiner(",", "[", "]");
        for (float value : vector) {
            joiner.add(Float.toString(value));
        }
        return joiner.toString();
    }
}
