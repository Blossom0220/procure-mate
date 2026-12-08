package com.procuremate.kb.api.dto;

import java.util.List;

/**
 * 检索入参（docs/03 3.10 {@code POST /kb/search}）。
 *
 * <p>{@code topK} 允许覆盖默认召回数，但会被 Service 夹到 {@code 1..50}——
 * 客户端传 1000 直接拖垮一次查询，夹紧比报错更友好。
 */
public record KbSearchRequest(String query, Integer topK, Filters filters) {

    /** 元数据过滤：类型多选，供应商/品类单选。 */
    public record Filters(List<String> docType, String supplierCode, String categoryCode) {
    }
}
