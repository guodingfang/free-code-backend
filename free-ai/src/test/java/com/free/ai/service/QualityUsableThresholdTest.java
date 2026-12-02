package com.free.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.ai.client.eval.EvalRemoteClient;
import com.free.ai.repository.AiQualityItemRepository;
import com.free.ai.service.impl.QualityOverviewServiceImpl;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 可用率门槛必须来自判据（库），不能写死在代码里。
 * <p>
 * 这一条是核对数据库时发现的真问题：`ai_eval_policy.minUsableRate` 存的是 0.9，
 * 而代码里写死 0.8。两者不一致意味着：
 * <ul>
 *   <li>库里配 0.9 却按 0.8 判定 —— 页面说"健康"、策略其实要求报警；</li>
 *   <li><b>改库里的值对判定毫无影响</b>，那个字段等于摆设。</li>
 * </ul>
 * 这直接违反本项目的一条原则：质量相关口径存库、不写死。
 * <p>
 * 这里用同一份评测结果、只改判据里的门槛，断言结论会跟着变 ——
 * 这是"真的读了库"而不是"碰巧数字对得上"的证据。
 */
class QualityUsableThresholdTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final EvalGrowthService growthService = mock(EvalGrowthService.class);
    private final EvalRemoteClient remoteClient = mock(EvalRemoteClient.class);
    private final com.free.ai.repository.AiGenSampleRepository sampleRepository =
            mock(com.free.ai.repository.AiGenSampleRepository.class);
    private final com.free.ai.repository.AiQualityCandidateRepository candidateRepository =
            mock(com.free.ai.repository.AiQualityCandidateRepository.class);
    private final AiQualityItemRepository itemRepository =
            mock(AiQualityItemRepository.class);

    private QualityOverviewServiceImpl service() {
        return new QualityOverviewServiceImpl(growthService, remoteClient, itemRepository,
                sampleRepository, candidateRepository);
    }

    /** 一次可用率 0.85 的评测结果（regression/latest 响应的形状） */
    private JsonNode regressionWithUsableRate(double rate) {
        String json = """
                { "code": 0, "data": {
                    "latest": { "runId": "r-1", "generatedAt": "2026-11-26T10:00:00",
                                "usable": 17, "totalCases": 20, "usableRate": %s,
                                "schemaValid": 20, "metricVersion": 2,
                                "renderInconclusive": 0, "observationGaps": 0 },
                    "previous": null, "crossMetricVersion": false,
                    "delta": null, "regressed": [], "fixed": []
                } }
                """.formatted(rate);
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 判据响应（policy/active 的 data 节点） */
    private JsonNode policyWithThreshold(double threshold) {
        try {
            return MAPPER.readTree("{\"version\":\"policy-test\",\"minUsableRate\":" + threshold + "}");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void givenGrowth() {
        // 线上指标给足样本、结构率达标，避免它们引入额外 issue 干扰断言
        when(growthService.summary(anyInt(), anyString(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(Map.of("sampleCount", 100, "structureRate", 1.0));
        when(growthService.trend(anyInt(), anyString(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(Map.of("points", List.of()));
        when(itemRepository.countByStatus(anyString())).thenReturn(0L);
        when(remoteClient.recentTasks(anyInt())).thenReturn(List.of());
        when(remoteClient.runCases(anyString())).thenReturn(null);
        when(remoteClient.activeCaseCount()).thenReturn(20);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> issuesOf(Map<String, Object> overview) {
        Map<String, Object> health = (Map<String, Object>) overview.get("health");
        return (List<Map<String, Object>>) health.get("issues");
    }

    @Test
    void thresholdComesFromPolicyNotFromCode() {
        givenGrowth();
        when(remoteClient.regressionLatest()).thenReturn(regressionWithUsableRate(0.85));

        // 判据要求 0.9 → 0.85 不达标，必须报
        when(remoteClient.activePolicy()).thenReturn(policyWithThreshold(0.9));
        var strict = service().overview(7);
        assertThat(issuesOf(strict))
                .as("判据门槛 0.9 > 可用率 0.85，应报不达标")
                .anyMatch(i -> "usable".equals(i.get("key")));

        // 同一份结果，判据放宽到 0.8 → 0.85 达标，不该报
        when(remoteClient.activePolicy()).thenReturn(policyWithThreshold(0.8));
        var loose = service().overview(7);
        assertThat(issuesOf(loose))
                .as("同一份结果，判据放宽到 0.8 后不应再报不达标")
                .noneMatch(i -> "usable".equals(i.get("key")));
    }

    @Test
    void fallsBackWhenPolicyUnavailable() {
        givenGrowth();
        when(remoteClient.regressionLatest()).thenReturn(regressionWithUsableRate(0.85));
        // 评测服务拿不到判据（null）→ 用兜底 0.8，0.85 达标，不该报
        when(remoteClient.activePolicy()).thenReturn(null);

        var overview = service().overview(7);
        assertThat(issuesOf(overview))
                .as("读不到判据时用兜底 0.8，0.85 不该报不达标")
                .noneMatch(i -> "usable".equals(i.get("key")));
    }

    @Test
    void rejectsOutOfRangeThreshold() {
        givenGrowth();
        when(remoteClient.regressionLatest()).thenReturn(regressionWithUsableRate(0.85));
        // 判据被写成百分数 90（而不是 0.9）→ 不能直接当 90 用，否则全部评测都会"不达标"
        when(remoteClient.activePolicy()).thenReturn(policyWithThreshold(90));

        var overview = service().overview(7);
        assertThat(issuesOf(overview))
                .as("非法门槛（90）应回退到兜底值，不能让所有评测都变红")
                .noneMatch(i -> "usable".equals(i.get("key")));
    }
}
