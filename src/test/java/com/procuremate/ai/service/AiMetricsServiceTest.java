package com.procuremate.ai.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 指标汇总单测：口径比数字重要——成功率的分母是"全部调用"（失败也占额度），
 * P95 用 nearest-rank，成本是估算值。
 */
@Tag("unit")
class AiMetricsServiceTest {

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
    }

    private Map<String, Object> row(String scene, long calls, long success, long tokenIn, long tokenOut,
                                    String cost, double avgLatency) {
        Map<String, Object> row = new HashMap<>();
        row.put("scene", scene);
        row.put("calls", calls);
        row.put("success_calls", success);
        row.put("token_in", tokenIn);
        row.put("token_out", tokenOut);
        row.put("cost", new BigDecimal(cost));
        row.put("avg_latency", avgLatency);
        return row;
    }

    @Test
    @DisplayName("多场景聚合：成功率为 success/calls，按调用量倒序")
    void aggregatesScenes() {
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(row("GENERAL", 10, 8, 1000, 2000, "0.005000", 120.0));
        rows.add(row("KB_QA", 4, 4, 400, 800, "0.002000", 300.0));
        when(jdbc.queryForList(contains("group by scene"), any(Object[].class))).thenReturn(rows);
        when(jdbc.queryForList(contains("select latency_ms"), eq(Integer.class), any(Object[].class)))
                .thenReturn(List.of(100, 120, 200, 240, 300, 400, 500, 600, 700, 800));

        AiMetricsService.Summary summary = new AiMetricsService(jdbc).summary(7);

        assertThat(summary.days()).isEqualTo(7);
        assertThat(summary.calls()).isEqualTo(14);
        assertThat(summary.successCalls()).isEqualTo(12);
        assertThat(summary.successRate()).isEqualTo(0.8571);
        assertThat(summary.tokenIn()).isEqualTo(1400);
        assertThat(summary.tokenOut()).isEqualTo(2800);
        assertThat(summary.cost()).isEqualByComparingTo(new BigDecimal("0.007000"));
        assertThat(summary.scenes()).hasSize(2);
        assertThat(summary.scenes().get(0).scene()).isEqualTo("GENERAL");
        assertThat(summary.scenes().get(0).successRate()).isEqualTo(0.8);
    }

    @Test
    @DisplayName("无数据时全部归零，不抛异常（新环境第一件事就是查这个接口）")
    void handlesEmptyWindow() {
        when(jdbc.queryForList(contains("group by scene"), any(Object[].class))).thenReturn(List.of());
        when(jdbc.queryForList(contains("select latency_ms"), eq(Integer.class), any(Object[].class)))
                .thenReturn(List.of());

        AiMetricsService.Summary summary = new AiMetricsService(jdbc).summary(null);

        assertThat(summary.days()).isEqualTo(7);
        assertThat(summary.calls()).isZero();
        assertThat(summary.successRate()).isZero();
        assertThat(summary.p95LatencyMs()).isZero();
        assertThat(summary.avgLatencyMs()).isZero();
        assertThat(summary.scenes()).isEmpty();
    }

    @Test
    @DisplayName("回看天数被夹到 1..90")
    void clampsDays() {
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
        when(jdbc.queryForList(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(List.of());

        AiMetricsService service = new AiMetricsService(jdbc);
        assertThat(service.summary(0).days()).isEqualTo(7);
        assertThat(service.summary(365).days()).isEqualTo(90);
        assertThat(service.summary(30).days()).isEqualTo(30);
    }

    @Test
    @DisplayName("P95 用 nearest-rank：10 个样本取第 10 个（最大）")
    void p95UsesNearestRank() {
        when(jdbc.queryForList(contains("group by scene"), any(Object[].class)))
                .thenReturn(List.of(row("GENERAL", 10, 10, 0, 0, "0.000000", 155.0)));
        List<Integer> latencies = List.of(10, 20, 30, 40, 50, 60, 70, 80, 90, 1000);
        when(jdbc.queryForList(contains("select latency_ms"), eq(Integer.class), any(Object[].class)))
                .thenReturn(latencies);

        AiMetricsService.Summary summary = new AiMetricsService(jdbc).summary(7);

        assertThat(summary.p95LatencyMs()).isEqualTo(1000);
    }

    @Test
    @DisplayName("平均延迟按调用量加权，不是各场景均值的平均")
    void averageLatencyIsWeighted() {
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(row("GENERAL", 9, 9, 0, 0, "0.000000", 100.0));
        rows.add(row("KB_QA", 1, 1, 0, 0, "0.000000", 1000.0));
        when(jdbc.queryForList(contains("group by scene"), any(Object[].class))).thenReturn(rows);
        when(jdbc.queryForList(contains("select latency_ms"), eq(Integer.class), any(Object[].class)))
                .thenReturn(List.of(100));

        AiMetricsService.Summary summary = new AiMetricsService(jdbc).summary(7);

        // 简单平均会是 550，加权后是 (9*100 + 1*1000)/10 = 190
        assertThat(summary.avgLatencyMs()).isEqualTo(190);
    }

    @Test
    @DisplayName("byScene 提供按场景取值的便捷视图")
    void bySceneIndexesMetrics() {
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(row("GENERAL", 3, 2, 0, 0, "0.000000", 50.0));
        when(jdbc.queryForList(contains("group by scene"), any(Object[].class))).thenReturn(rows);
        when(jdbc.queryForList(contains("select latency_ms"), eq(Integer.class), any(Object[].class)))
                .thenReturn(List.of(50));

        Map<String, AiMetricsService.SceneMetric> byScene = new AiMetricsService(jdbc).byScene(7);

        assertThat(byScene).containsKey("GENERAL");
        assertThat(byScene.get("GENERAL").calls()).isEqualTo(3);
    }

    @Test
    @DisplayName("since 落在回看窗口的起点，供前端画时间轴")
    void sinceIsWindowStart() {
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
        when(jdbc.queryForList(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(List.of());

        LocalDateTime before = LocalDateTime.now().minusDays(3).minusMinutes(1);
        AiMetricsService.Summary summary = new AiMetricsService(jdbc).summary(3);

        assertThat(summary.since()).isAfter(before);
    }
}
