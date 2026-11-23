package com.free.ai.service;

import com.free.ai.model.document.AiGenMetric;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.service.impl.EvalGrowthServiceImpl;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 生成质量统计的口径。
 * <p>
 * 重点锁一条：每日自检写下的 marker **不是一次生成**，不能算进样本。
 * 否则每个开启自检的日子都会多一条「零错误样本」，把零错率一路抬高 ——
 * 看起来质量在变好，其实是自己的审计记录在污染分母。
 */
class EvalGrowthServiceTest {

    private final AiGenMetricRepository repository = mock(AiGenMetricRepository.class);
    private final EvalGrowthServiceImpl service = new EvalGrowthServiceImpl(repository);

    private AiGenMetric row(String scene, int errors, String propTypeIssuePath) {
        AiGenMetric metric = new AiGenMetric();
        metric.setScene(scene);
        metric.setErrorCount(errors);
        metric.setWarningCount(errors == 0 ? 0 : 1);
        metric.setRepairRounds(0);
        metric.setFingerprint("fp-1");
        metric.setCreatedAt(LocalDateTime.now());
        if (propTypeIssuePath != null) {
            metric.setIssuePaths(List.of(propTypeIssuePath));
        }
        return metric;
    }

    private void given(List<AiGenMetric> rows) {
        when(repository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(any()))
                .thenReturn(rows);
    }

    @Test
    void selfCheckMarkersAreExcludedFromSamples() {
        // 2 次真实生成（都有错误）+ 3 条自检 marker
        given(List.of(
                row("page_generate", 2, null),
                row("page_generate", 1, null),
                row("eval_daily_selfcheck", 0, null),
                row("eval_daily_selfcheck", 0, null),
                row("eval_daily_selfcheck", 0, null)));

        Map<String, Object> summary = service.summary(7);

        // 只算 2 条真实生成，marker 全部排除
        assertThat(summary.get("sampleCount")).isEqualTo(2);
        // 两次都有错 → 零错率 0；如果 marker 被算进来会变成 3/5 = 0.6
        assertThat(summary.get("errorFreeRate")).isEqualTo(0.0);
    }

    @Test
    void trendAlsoExcludesMarkers() {
        given(List.of(
                row("page_generate", 0, null),
                row("eval_daily_selfcheck", 0, null)));

        Map<String, Object> trend = service.trend(7);

        assertThat(trend.get("sampleCount")).isEqualTo(1);
    }

    @Test
    void topIssuePathsAreAggregatedByFrequency() {
        given(List.of(
                row("page_generate", 1, "UNKNOWN_PROP props.pageSize"),
                row("page_generate", 1, "UNKNOWN_PROP props.pageSize"),
                row("page_generate", 1, "PROP_TYPE props.configField")));

        Map<String, Object> summary = service.summary(7);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> top = (List<Map<String, Object>>) summary.get("topIssuePaths");
        assertThat(top).isNotEmpty();
        assertThat(top.get(0).get("item")).isEqualTo("UNKNOWN_PROP props.pageSize");
        assertThat(top.get(0).get("count")).isEqualTo(2);
    }

    /** 空窗口返回 null 指标而不是 0：前端据 sampleCount === 0 显示空态 */
    @Test
    void emptyWindowYieldsNullRates() {
        given(List.of());

        Map<String, Object> summary = service.summary(7);

        assertThat(summary.get("sampleCount")).isEqualTo(0);
        assertThat(summary.get("errorFreeRate")).isNull();
        assertThat(summary.get("propTypeRate")).isNull();
    }
}
