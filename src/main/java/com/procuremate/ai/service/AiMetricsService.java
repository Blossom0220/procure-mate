package com.procuremate.ai.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 指标汇总（T6.2）：把 {@code as_ai_call_log} 聚合成"能不能用、贵不贵、慢不慢"。
 *
 * <p>P95 在内存里算而不是写 SQL：MySQL 5.7 没有窗口函数，8.0 有但为了一个分位数
 * 上 `PERCENTILE_CONT` 不划算；日志表按天回捞的量级是几千行，取列表排序更直白。
 *
 * <p><b>成本是估算值</b>（{@code ai.pricing} × token），不是账单——报告里必须标清楚，
 * 否则容易被当成财务口径。
 */
@Service
public class AiMetricsService {

    private static final Logger log = LoggerFactory.getLogger(AiMetricsService.class);
    /** 默认回看 7 天：周报/演示都够用，数据量也可控。 */
    private static final int DEFAULT_DAYS = 7;
    private static final int MAX_DAYS = 90;

    private final JdbcTemplate jdbc;

    public AiMetricsService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 汇总最近 {@code days} 天的调用。
     *
     * @param days 回看天数，{@code null} 或越界时夹到 {@code 1..90}
     */
    public Summary summary(Integer days) {
        int window = days == null || days < 1 ? DEFAULT_DAYS : Math.min(days, MAX_DAYS);
        LocalDateTime since = LocalDateTime.now().minusDays(window);

        List<Map<String, Object>> rows = jdbc.queryForList("""
                select scene,
                       count(*)                 as calls,
                       sum(case when is_success = 1 then 1 else 0 end) as success_calls,
                       sum(token_in)            as token_in,
                       sum(token_out)           as token_out,
                       sum(cost)                as cost,
                       avg(latency_ms)          as avg_latency
                from as_ai_call_log
                where created_at >= ?
                group by scene
                """, since);

        List<SceneMetric> scenes = new ArrayList<>(rows.size());
        long totalCalls = 0;
        long totalSuccess = 0;
        long totalIn = 0;
        long totalOut = 0;
        BigDecimal totalCost = BigDecimal.ZERO;
        long weightedLatency = 0;
        for (Map<String, Object> row : rows) {
            SceneMetric metric = toMetric(row, since);
            scenes.add(metric);
            totalCalls += metric.calls();
            totalSuccess += metric.successCalls();
            totalIn += metric.tokenIn();
            totalOut += metric.tokenOut();
            totalCost = totalCost.add(metric.cost());
            weightedLatency += (long) metric.avgLatencyMs() * metric.calls();
        }
        scenes.sort(Comparator.comparingLong(SceneMetric::calls).reversed());

        int p95 = percentile(since);
        int avgLatency = totalCalls == 0 ? 0 : (int) (weightedLatency / totalCalls);
        double successRate = totalCalls == 0 ? 0.0
                : BigDecimal.valueOf(totalSuccess)
                .divide(BigDecimal.valueOf(totalCalls), 4, RoundingMode.HALF_UP).doubleValue();

        log.debug("AI 指标汇总: days={}, calls={}", window, totalCalls);
        return new Summary(window, since, totalCalls, totalSuccess, successRate,
                avgLatency, p95, totalIn, totalOut,
                totalCost.setScale(6, RoundingMode.HALF_UP), scenes);
    }

    private SceneMetric toMetric(Map<String, Object> row, LocalDateTime since) {
        String scene = String.valueOf(row.get("scene"));
        long calls = number(row.get("calls")).longValue();
        long success = number(row.get("success_calls")).longValue();
        long tokenIn = number(row.get("token_in")).longValue();
        long tokenOut = number(row.get("token_out")).longValue();
        BigDecimal cost = row.get("cost") == null ? BigDecimal.ZERO : new BigDecimal(row.get("cost").toString());
        int avgLatency = number(row.get("avg_latency")).intValue();
        double rate = calls == 0 ? 0.0
                : BigDecimal.valueOf(success).divide(BigDecimal.valueOf(calls), 4, RoundingMode.HALF_UP).doubleValue();
        int sceneP95 = percentileOfScene(scene, since);
        return new SceneMetric(scene, calls, success, rate, avgLatency, sceneP95,
                tokenIn, tokenOut, cost.setScale(6, RoundingMode.HALF_UP));
    }

    /** 全量 P95：取窗口内的延迟列表排序后按 nearest-rank 取位。 */
    private int percentile(LocalDateTime since) {
        return percentile(jdbc.queryForList(
                "select latency_ms from as_ai_call_log where created_at >= ?", Integer.class, since));
    }

    private int percentileOfScene(String scene, LocalDateTime since) {
        return percentile(jdbc.queryForList(
                "select latency_ms from as_ai_call_log where created_at >= ? and scene = ?",
                Integer.class, since, scene));
    }

    private int percentile(List<Integer> values) {
        if (values == null || values.isEmpty()) {
            return 0;
        }
        List<Integer> sorted = values.stream().filter(v -> v != null).sorted().toList();
        if (sorted.isEmpty()) {
            return 0;
        }
        int rank = (int) Math.ceil(sorted.size() * 0.95);
        return sorted.get(Math.min(Math.max(rank - 1, 0), sorted.size() - 1));
    }

    private static Number number(Object value) {
        return value == null ? 0 : (Number) value;
    }

    /**
     * 汇总结果。
     *
     * @param cost 估算成本，单位与 {@code ai.pricing} 一致（元/千 token）
     */
    public record Summary(
            int days,
            LocalDateTime since,
            long calls,
            long successCalls,
            double successRate,
            int avgLatencyMs,
            int p95LatencyMs,
            long tokenIn,
            long tokenOut,
            BigDecimal cost,
            List<SceneMetric> scenes) {
    }

    /** 单场景指标。 */
    public record SceneMetric(
            String scene,
            long calls,
            long successCalls,
            double successRate,
            int avgLatencyMs,
            int p95LatencyMs,
            long tokenIn,
            long tokenOut,
            BigDecimal cost) {
    }

    /** 按场景返回指标明细，供脚本做"某场景必须出现过"这类断言。 */
    public Map<String, SceneMetric> byScene(Integer days) {
        Map<String, SceneMetric> map = new LinkedHashMap<>();
        for (SceneMetric metric : summary(days).scenes()) {
            map.put(metric.scene(), metric);
        }
        return map;
    }
}
