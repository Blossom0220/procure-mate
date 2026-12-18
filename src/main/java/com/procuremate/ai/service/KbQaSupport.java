package com.procuremate.ai.service;

import com.procuremate.kb.api.dto.KbSearchResponse;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code KB_QA} 场景的 RAG 拼装（docs/04 4.6「引用回填」、docs/05 5.5「RAG 分支」）。
 *
 * <p>这里只做纯函数：把检索命中的切片拼成 {@code <context>} 块、把命中的元数据
 * 转成 {@code citations} 列表、以及无命中时的固定话术。**不依赖 Spring**，方便单测
 * 覆盖编号/截断/字段齐全。
 *
 * <p>编号规则：模型只看到 {@code [1]..[n]}，服务端按同一序号把命中映射回
 * {@code chunkId/documentId/pageNo/title}——禁止让模型输出文件名或页码
 * （docs/04 4.6「引用回填」）。
 */
public final class KbQaSupport {

    /** 无命中时的固定话术（docs/05 5.5）；与 {@code kb-qa.st} 第 3 条一致。 */
    public static final String NO_EVIDENCE = "知识库中未找到相关依据。";

    /** 单条切片拼进上下文的字符上限，防上下文被一份长文档吃满。 */
    public static final int MAX_HIT_CHARS = 1200;

    private KbQaSupport() {
    }

    /**
     * 拼 {@code <context>} 块：每条前置 {@code [n]} 编号，带《标题》与页码（若有），
     * 正文截断到 {@code maxCharsPerHit} 字符。
     */
    public static String buildContext(List<KbSearchResponse.Hit> hits, int maxCharsPerHit) {
        StringBuilder sb = new StringBuilder("<context>\n");
        for (int i = 0; i < hits.size(); i++) {
            KbSearchResponse.Hit hit = hits.get(i);
            sb.append('[').append(i + 1).append("] ");
            if (hit.title() != null && !hit.title().isBlank()) {
                sb.append('《').append(hit.title()).append('》');
            }
            if (hit.pageNo() != null) {
                sb.append(" 第").append(hit.pageNo()).append("页");
            }
            sb.append('\n');
            sb.append(truncate(hit.content(), maxCharsPerHit)).append("\n\n");
        }
        sb.append("</context>");
        return sb.toString();
    }

    /** 场景模板 + 上下文块。 */
    public static String systemWithContext(String baseSystem, List<KbSearchResponse.Hit> hits, int maxCharsPerHit) {
        return (baseSystem == null ? "" : baseSystem) + "\n\n" + buildContext(hits, maxCharsPerHit);
    }

    /** 一条命中 → 一个引用对象：{@code {index,title,pageNo,chunkId,documentId}}。 */
    public static Map<String, Object> citation(int index, KbSearchResponse.Hit hit) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("index", index);
        map.put("title", hit.title());
        map.put("pageNo", hit.pageNo());
        map.put("chunkId", hit.chunkId());
        map.put("documentId", hit.documentId());
        return map;
    }

    /** 全部命中按序编号成引用列表；{@code hits} 为空时返回空列表。 */
    public static List<Map<String, Object>> citations(List<KbSearchResponse.Hit> hits) {
        List<Map<String, Object>> list = new ArrayList<>(hits.size());
        for (int i = 0; i < hits.size(); i++) {
            list.add(citation(i + 1, hits.get(i)));
        }
        return list;
    }

    private static String truncate(String content, int maxChars) {
        if (content == null) {
            return "";
        }
        return content.length() <= maxChars ? content : content.substring(0, maxChars) + "…";
    }
}
