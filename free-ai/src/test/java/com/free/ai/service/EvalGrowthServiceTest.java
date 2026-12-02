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
    private final com.free.ai.repository.AiQualityItemRepository itemRepository =
            mock(com.free.ai.repository.AiQualityItemRepository.class);
    private final EvalGrowthServiceImpl service =
            new EvalGrowthServiceImpl(repository, itemRepository);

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

    // ------------------------------------------------------------------ 失败进分母

    private AiGenMetric failure(String scene, String outcome) {
        AiGenMetric metric = new AiGenMetric();
        metric.setScene(scene);
        metric.setOutcome(outcome);
        metric.setSource(AiGenMetric.SOURCE_USER);
        metric.setErrorMessage("1200: AI 生成超时");
        metric.setFingerprint("fp-1");
        metric.setCreatedAt(LocalDateTime.now());
        return metric;
    }

    /**
     * 核心口径：失败必须进「样本数」，但不能进「零错率」的分母。
     * <p>
     * 老实现只在成功收尾写埋点，于是"十次请求三次超时"时零错率仍显示 100%——
     * 用户体感与看板完全相反，这比没有看板更糟。
     */
    @Test
    void failuresCountAsAttemptsButNotAsErrorFreeSamples() {
        given(List.of(
                row("page_generate", 0, null),
                row("page_generate", 0, null),
                failure("page_generate", AiGenMetric.OUTCOME_TIMEOUT),
                failure("page_generate", AiGenMetric.OUTCOME_EMPTY)));

        Map<String, Object> summary = service.summary(7);

        // 尝试 4 次：这是「用户点了几次」
        assertThat(summary.get("sampleCount")).isEqualTo(4);
        assertThat(summary.get("successCount")).isEqualTo(2);
        assertThat(summary.get("failureCount")).isEqualTo(2);
        assertThat(summary.get("successRate")).isEqualTo(0.5);
        // 零错率只在成功的 2 条里算：2/2，而不是 2/4
        assertThat(summary.get("errorFreeRate")).isEqualTo(1.0);
        // 失败原因要能看到分布
        @SuppressWarnings("unchecked")
        Map<String, Integer> outcomes = (Map<String, Integer>) summary.get("outcomes");
        assertThat(outcomes.get(AiGenMetric.OUTCOME_TIMEOUT)).isEqualTo(1);
        assertThat(outcomes.get(AiGenMetric.OUTCOME_SUCCESS)).isEqualTo(2);
    }

    /** 全部失败时比率给 null：算出「零错率 0%」会把"没拿到结果"画成"质量崩塌" */
    @Test
    void allFailedYieldsNullQualityRates() {
        given(List.of(
                failure("page_generate", AiGenMetric.OUTCOME_ERROR),
                failure("page_generate", AiGenMetric.OUTCOME_CANCELLED)));

        Map<String, Object> summary = service.summary(7);

        assertThat(summary.get("sampleCount")).isEqualTo(2);
        assertThat(summary.get("successRate")).isEqualTo(0.0);
        assertThat(summary.get("errorFreeRate")).isNull();
        assertThat(summary.get("firstPassRate")).isNull();
    }

    /** 老数据没有 outcome 字段：必须按成功处理，否则历史样本全部掉出统计 */
    @Test
    void legacyRowsWithoutOutcomeAreTreatedAsSuccess() {
        AiGenMetric legacy = row("page_generate", 0, null);
        legacy.setOutcome(null);
        given(List.of(legacy));

        Map<String, Object> summary = service.summary(7);

        assertThat(summary.get("successCount")).isEqualTo(1);
        assertThat(summary.get("errorFreeRate")).isEqualTo(1.0);
    }

    // ------------------------------------------------------------------ 评测流量隔离

    /**
     * 评测脚本走的是和生产完全相同的接口，不排除的话每跑一轮全量就污染 11 条线上样本。
     */
    @Test
    void evalTrafficIsExcludedByDefault() {
        AiGenMetric user = row("page_generate", 1, null);
        user.setSource(AiGenMetric.SOURCE_USER);
        AiGenMetric eval = row("page_generate", 0, null);
        eval.setSource(AiGenMetric.SOURCE_EVAL);
        given(List.of(user, eval));

        Map<String, Object> summary = service.summary(7, null, false);

        // 只剩真实用户那一条（它有 1 个错误），零错率 0
        assertThat(summary.get("sampleCount")).isEqualTo(1);
        assertThat(summary.get("errorFreeRate")).isEqualTo(0.0);
    }

    @Test
    void evalTrafficCanBeIncludedExplicitly() {
        AiGenMetric user = row("page_generate", 1, null);
        user.setSource(AiGenMetric.SOURCE_USER);
        AiGenMetric eval = row("page_generate", 0, null);
        eval.setSource(AiGenMetric.SOURCE_EVAL);
        given(List.of(user, eval));

        Map<String, Object> summary = service.summary(7, null, true);

        assertThat(summary.get("sampleCount")).isEqualTo(2);
        assertThat(summary.get("errorFreeRate")).isEqualTo(0.5);
    }

    // ------------------------------------------------------------------ 场景过滤

    /**
     * 结构化场景（api_generate / copy_generate …）不做业务校验，errorCount 恒 0。
     * 混进页面场景的统计里会把零错率抬向 100%，和页面生成的真实质量无关。
     */
    @Test
    void scenePrefixFiltersOutUnrelatedScenes() {
        given(List.of(
                row("page_generate", 1, null),
                row("page_generate_from_plan", 0, null),
                row("copy_generate", 0, null),
                row("api_generate", 0, null)));

        Map<String, Object> pageOnly = service.summary(7, "page_", false);
        assertThat(pageOnly.get("sampleCount")).isEqualTo(2);
        // 页面场景 1 错 1 对 → 50%（不传 scene 时会被结构化场景稀释成 75%）
        assertThat(pageOnly.get("errorFreeRate")).isEqualTo(0.5);

        Map<String, Object> all = service.summary(7, null, false);
        assertThat(all.get("sampleCount")).isEqualTo(4);
        assertThat(all.get("errorFreeRate")).isEqualTo(0.75);
    }

    @Test
    void exactSceneAlsoMatches() {
        given(List.of(
                row("page_generate", 0, null),
                row("page_modify", 1, null)));

        Map<String, Object> summary = service.summary(7, "page_generate", false);

        assertThat(summary.get("sampleCount")).isEqualTo(1);
    }

    /** 趋势的口径必须和汇总一致，否则指标卡与折线对不上 */
    @Test
    void trendUsesSameExclusionsAsSummary() {
        given(List.of(
                row("page_generate", 0, null),
                failure("page_generate", AiGenMetric.OUTCOME_TIMEOUT)));

        Map<String, Object> trend = service.trend(7);

        assertThat(trend.get("sampleCount")).isEqualTo(2);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> points = (List<Map<String, Object>>) trend.get("points");
        assertThat(points).hasSize(1);
        assertThat(points.get(0).get("sampleCount")).isEqualTo(2);
        assertThat(points.get(0).get("successCount")).isEqualTo(1);
        // 成功样本 1 条且零错 → 100%，不是 1/2
        assertThat(points.get(0).get("errorFreeRate")).isEqualTo(1.0);
    }

    // ------------------------------------------------------------------ 指纹分段

    private AiGenMetric at(LocalDateTime when, String fingerprint) {
        AiGenMetric metric = row("page_generate", 0, null);
        metric.setFingerprint(fingerprint);
        metric.setCreatedAt(when);
        return metric;
    }

    /**
     * ★ 一天的指纹取「众数」，不是「最后一条」。
     * <p>
     * 真实数据里一天通常混着多个场景（page_generate / page_modify /
     * page_generate_from_plan），而指纹含场景。取最后一条等于让"那天最后跑的是哪个场景"
     * 决定这一天的指纹 —— 实测 5 天出现 5 个不同指纹，趋势被迫每天切段，
     * 折线退化成一堆孤立的点。
     */
    @Test
    void dailyFingerprintIsTheDominantOneNotTheLastRow() {
        LocalDateTime day = LocalDateTime.now().withHour(10);
        given(List.of(
                at(day, "fp-page-generate"),
                at(day.plusMinutes(1), "fp-page-generate"),
                // 当天最后一条是 modify：按"取最后一条"就会把这一天标成 modify 的指纹
                at(day.plusMinutes(2), "fp-page-modify")));

        Map<String, Object> trend = service.trend(7);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> points = (List<Map<String, Object>>) trend.get("points");
        assertThat(points).hasSize(1);
        assertThat(points.get(0).get("fingerprintHash")).isEqualTo("fp-page-generate");
        // 当天混合了多个指纹：单独标出来，与"跨天条件变了"是两个信号
        assertThat(points.get(0).get("mixedCondition")).isEqualTo(true);
        assertThat(trend.get("mixedCondition")).isEqualTo(true);
    }

    /**
     * 「条件变过」按每天的指纹比较，不按每一行。
     * <p>
     * 按行比几乎永远为 true（实测一天里就有 9 个不同指纹），
     * 于是提示天天出现，人就会学会忽略它。
     */
    @Test
    void fingerprintChangedComparesDaysNotRows() {
        LocalDateTime day = LocalDateTime.now().withHour(9);
        given(List.of(
                // 同一天里指纹不同，但当天众数一致 → 不算"跨天变化"
                at(day, "fp-a"),
                at(day.plusMinutes(1), "fp-a"),
                at(day.plusMinutes(2), "fp-b")));

        Map<String, Object> trend = service.trend(7);
        assertThat(trend.get("fingerprintChanged")).isEqualTo(false);
        assertThat(trend.get("mixedCondition")).isEqualTo(true);

        // 摘要用同一套口径，否则指标卡和折线会给出互相矛盾的结论
        given(List.of(
                at(day, "fp-a"),
                at(day.plusMinutes(1), "fp-a"),
                at(day.plusMinutes(2), "fp-b")));
        Map<String, Object> summary = service.summary(7);
        assertThat(summary.get("fingerprintChanged")).isEqualTo(false);
        assertThat(summary.get("fingerprint")).isEqualTo("fp-a");
        assertThat(summary.get("mixedCondition")).isEqualTo(true);
    }

    /** 真的跨天换了指纹 → 这句话必须出现（否则等于把真实变更藏起来） */
    @Test
    void crossDayFingerprintChangeIsStillReported() {
        LocalDateTime day = LocalDateTime.now().withHour(9);
        given(List.of(
                at(day.minusDays(1), "fp-old"),
                at(day, "fp-new")));

        Map<String, Object> trend = service.trend(7);
        assertThat(trend.get("fingerprintChanged")).isEqualTo(true);
    }

    /** 平票时取字典序最小的：否则同样数据两次刷新可能给出不同分段 */
    @Test
    void tieBreaksDeterministically() {
        LocalDateTime day = LocalDateTime.now().withHour(9);
        given(List.of(at(day, "fp-b"), at(day.plusMinutes(1), "fp-a")));

        Map<String, Object> first = service.trend(7);
        Map<String, Object> second = service.trend(7);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> points = (List<Map<String, Object>>) first.get("points");
        assertThat(points.get(0).get("fingerprintHash")).isEqualTo("fp-a");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> again = (List<Map<String, Object>>) second.get("points");
        assertThat(again.get(0).get("fingerprintHash")).isEqualTo("fp-a");
    }

    /** 指纹全空时不能编造一个值：返回 null，前端会当成"未知条件" */
    @Test
    void nullFingerprintsStayNull() {
        AiGenMetric metric = row("page_generate", 0, null);
        metric.setFingerprint(null);
        given(List.of(metric));

        Map<String, Object> trend = service.trend(7);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> points = (List<Map<String, Object>>) trend.get("points");
        assertThat(points.get(0).get("fingerprintHash")).isNull();
        assertThat(points.get(0).get("mixedCondition")).isEqualTo(false);
        assertThat(trend.get("fingerprintChanged")).isEqualTo(false);
    }
}
