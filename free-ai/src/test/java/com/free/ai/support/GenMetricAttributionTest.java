package com.free.ai.support;

import com.free.ai.model.document.AiGenMetric;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 失败归因。
 * <p>
 * 归因的价值在"路由"而不是"分类"：同一句"失败 30%"，归到超时就该查预算，
 * 归到契约就该修契约，归到资源就该找资源维护方。归错了，整个团队会一起修错地方。
 */
class GenMetricAttributionTest {

    private AiGenMetric success(int errors, List<String> errorCodes) {
        AiGenMetric metric = new AiGenMetric();
        metric.setOutcome(AiGenMetric.OUTCOME_SUCCESS);
        metric.setErrorCount(errors);
        metric.setErrorCodes(errorCodes);
        return metric;
    }

    private AiGenMetric failure(String outcome, String message) {
        AiGenMetric metric = new AiGenMetric();
        metric.setOutcome(outcome);
        metric.setErrorMessage(message);
        return metric;
    }

    @Test
    void cleanSuccessHasNoBucket() {
        assertThat(GenMetricAttribution.of(success(0, List.of()))).isNull();
    }

    @Test
    void outcomeDrivesTimeoutAndRandom() {
        assertThat(GenMetricAttribution.of(failure(AiGenMetric.OUTCOME_TIMEOUT, "1200: 超时")))
                .isEqualTo(GenMetricAttribution.TIMEOUT);
        // 空输出 / 上游异常 / 取消 都归随机：它们不是"模型写错了结构"
        assertThat(GenMetricAttribution.of(failure(AiGenMetric.OUTCOME_EMPTY, "无内容")))
                .isEqualTo(GenMetricAttribution.RANDOM);
        assertThat(GenMetricAttribution.of(failure(AiGenMetric.OUTCOME_ERROR, "上游 500")))
                .isEqualTo(GenMetricAttribution.RANDOM);
        assertThat(GenMetricAttribution.of(failure(AiGenMetric.OUTCOME_CANCELLED, "断开")))
                .isEqualTo(GenMetricAttribution.RANDOM);
    }

    /**
     * 资源类优先于契约类：资源没同步时模型写什么都不对，
     * 归到"契约"会让人去改契约，白改。
     */
    @Test
    void resourceCodesTakePrecedenceOverContract() {
        AiGenMetric metric = success(2, List.of("MISSING_RESOURCE", "PROP_TYPE"));
        assertThat(GenMetricAttribution.of(metric)).isEqualTo(GenMetricAttribution.RESOURCE);
    }

    @Test
    void contractCodesRouteToContract() {
        assertThat(GenMetricAttribution.of(success(1, List.of("PROP_TYPE"))))
                .isEqualTo(GenMetricAttribution.CONTRACT);
        assertThat(GenMetricAttribution.of(success(1, List.of("UNKNOWN_PROP"))))
                .isEqualTo(GenMetricAttribution.CONTRACT);
    }

    /** 有错但识别不出类型：宁可粗一点归结构，也不能丢样本 */
    @Test
    void unknownErrorCodesFallBackToStructure() {
        assertThat(GenMetricAttribution.of(success(1, List.of("SCHEMA_SHAPE"))))
                .isEqualTo(GenMetricAttribution.STRUCTURE);
    }

    /** 老数据 outcome=null 且无错误 → 视为成功且干净 */
    @Test
    void legacyRowWithoutOutcomeIsClean() {
        AiGenMetric legacy = new AiGenMetric();
        legacy.setErrorCodes(List.of());
        assertThat(GenMetricAttribution.of(legacy)).isNull();
    }

    @Test
    void aggregateCountsBucketsAndKeepsEvidence() {
        Map<String, Object> result = GenMetricAttribution.aggregate(List.of(
                success(0, List.of()),
                failure(AiGenMetric.OUTCOME_TIMEOUT, "1200: AI 生成超时"),
                failure(AiGenMetric.OUTCOME_TIMEOUT, "1200: AI 生成超时"),
                success(1, List.of("PROP_TYPE")),
                success(1, List.of("MISSING_RESOURCE"))));

        assertThat(result.get("attributed")).isEqualTo(4);
        @SuppressWarnings("unchecked")
        Map<String, Integer> counts = (Map<String, Integer>) result.get("counts");
        assertThat(counts.get(GenMetricAttribution.TIMEOUT)).isEqualTo(2);
        assertThat(counts.get(GenMetricAttribution.CONTRACT)).isEqualTo(1);
        assertThat(counts.get(GenMetricAttribution.RESOURCE)).isEqualTo(1);
        assertThat(counts.get(GenMetricAttribution.STRUCTURE)).isZero();

        @SuppressWarnings("unchecked")
        Map<String, List<Map<String, Object>>> evidence =
                (Map<String, List<Map<String, Object>>>) result.get("evidence");
        assertThat(evidence.get(GenMetricAttribution.TIMEOUT).get(0).get("count")).isEqualTo(2);
    }

    /** 归因必须互斥：否则各桶之和会大于失败数，页面上的占比永远是错的 */
    @Test
    void bucketsAreMutuallyExclusive() {
        Map<String, Object> result = GenMetricAttribution.aggregate(List.of(
                success(1, List.of("PROP_TYPE")),
                failure(AiGenMetric.OUTCOME_TIMEOUT, "超时")));
        @SuppressWarnings("unchecked")
        Map<String, Integer> counts = (Map<String, Integer>) result.get("counts");
        int sum = counts.values().stream().mapToInt(Integer::intValue).sum();
        assertThat(sum).isEqualTo(result.get("attributed"));
    }
}
