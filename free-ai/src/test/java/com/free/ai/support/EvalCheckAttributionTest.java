package com.free.ai.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 评测侧归因。
 * <p>
 * 这里最关键的一条不是"分到哪个桶"，而是**哪些用例该被归因**。
 * 真实踩到过：`schema 2/2 全过`，归因却说 `failedCases=2` —— 因为
 * `failedChecks` 里混着 soft 观察项（`api:` / `field:` 这类"有则更好"的信号）。
 * 看板上"零失败"和"2 条失败归因"同时出现，用户只能认为看板不可信。
 */
class EvalCheckAttributionTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private JsonNode json(String raw) {
        try {
            return objectMapper.readTree(raw);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void checkNamePrefixMapsToBucket() {
        assertThat(EvalCheckAttribution.of("sse")).isEqualTo(GenMetricAttribution.TIMEOUT);
        assertThat(EvalCheckAttribution.of("ds:trading_unit_list"))
                .isEqualTo(GenMetricAttribution.RESOURCE);
        assertThat(EvalCheckAttribution.of("hasDataSource"))
                .isEqualTo(GenMetricAttribution.RESOURCE);
        assertThat(EvalCheckAttribution.of("type:TablePro"))
                .isEqualTo(GenMetricAttribution.REQUIREMENT);
        assertThat(EvalCheckAttribution.of("child:Tabs>TabPanelPage"))
                .isEqualTo(GenMetricAttribution.REQUIREMENT);
        assertThat(EvalCheckAttribution.of("parseOk"))
                .isEqualTo(GenMetricAttribution.STRUCTURE);
        assertThat(EvalCheckAttribution.of("applySmoke"))
                .isEqualTo(GenMetricAttribution.STRUCTURE);
        // 认不出来的名字返回 null，不能瞎归到某个桶里
        assertThat(EvalCheckAttribution.of("someUnknownCheck")).isNull();
        assertThat(EvalCheckAttribution.of(null)).isNull();
    }

    /** 资源类优先于需求类：hasDataSource 失败看起来像"页面缺数据"，根因是资源没绑 */
    @Test
    void resourceWinsOverRequirementForBindingChecks() {
        assertThat(EvalCheckAttribution.of("minSelectOptions"))
                .isEqualTo(GenMetricAttribution.RESOURCE);
        assertThat(EvalCheckAttribution.of("field:timeAxis"))
                .isEqualTo(GenMetricAttribution.RESOURCE);
    }

    /**
     * 通过但带 soft 观察项未达 → **不归因**。
     * 这是本类的核心断言（对应真实 bug）。
     */
    @Test
    void passedCaseWithOnlySoftObservationsIsNotAttributed() {
        Map<String, Object> result = EvalCheckAttribution.aggregate(json("""
                [
                  { "id": "P2-G02", "passed": true, "usable": true,
                    "failedChecks": ["ds:trading_unit_list", "field:timeAxis"],
                    "failedHardChecks": [] },
                  { "id": "P2-G09", "passed": true, "usable": true,
                    "failedChecks": ["field:cc"], "failedHardChecks": [] }
                ]
                """));

        assertThat(result.get("failedCases")).isEqualTo(0);
        @SuppressWarnings("unchecked")
        Map<String, Integer> counts = (Map<String, Integer>) result.get("counts");
        assertThat(counts.values()).allMatch(value -> value == 0);
    }

    /** 硬失败断言才进桶 */
    @Test
    void hardFailuresAreAttributed() {
        Map<String, Object> result = EvalCheckAttribution.aggregate(json("""
                [
                  { "id": "P2-G03", "passed": false, "usable": false,
                    "failedChecks": ["type:ChartPro", "field:ce"],
                    "failedHardChecks": ["type:ChartPro"] }
                ]
                """));

        assertThat(result.get("failedCases")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        Map<String, Integer> counts = (Map<String, Integer>) result.get("counts");
        assertThat(counts.get(GenMetricAttribution.REQUIREMENT)).isEqualTo(1);
        // field: 是 soft，没有进 failedHardChecks，所以资源桶不应被计数
        assertThat(counts.get(GenMetricAttribution.RESOURCE)).isZero();
    }

    /** 结构合法但不可用（例如有数据组件却没绑来源）也要归因 */
    @Test
    void usableFalseIsAttributedEvenWhenPassed() {
        Map<String, Object> result = EvalCheckAttribution.aggregate(json("""
                [
                  { "id": "P2-G01", "passed": true, "usable": false,
                    "failedHardChecks": ["hasDataSource"] }
                ]
                """));

        assertThat(result.get("failedCases")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        Map<String, Integer> counts = (Map<String, Integer>) result.get("counts");
        assertThat(counts.get(GenMetricAttribution.RESOURCE)).isEqualTo(1);
    }

    /** 老数据没有 failedHardChecks：退回 failedChecks，但要先过"真的失败"这一关 */
    @Test
    void legacyPayloadFallsBackToFailedChecks() {        Map<String, Object> result = EvalCheckAttribution.aggregate(json("""
                [
                  { "id": "P2-G03", "failedChecks": ["type:ChartPro"] }
                ]
                """));

        // 缺 passed / usable 字段时按通过处理 → 不归因
        assertThat(result.get("failedCases")).isEqualTo(0);
    }

    /** 判失败但一个断言名都没有：仍计一条失败，否则"失败数"对不上 */
    @Test
    void failedCaseWithoutChecksStillCounted() {
        Map<String, Object> result = EvalCheckAttribution.aggregate(json("""
                [ { "id": "P2-G07", "passed": false, "failedHardChecks": [] } ]
                """));

        assertThat(result.get("failedCases")).isEqualTo(1);
    }

    /** 证据带用例 id，页面才能下钻到具体哪条 */
    @Test
    void evidenceCarriesCaseId() {
        Map<String, Object> result = EvalCheckAttribution.aggregate(json("""
                [ { "id": "P2-G11", "passed": false,
                    "failedHardChecks": ["parseOk", "parseOk"] } ]
                """));

        @SuppressWarnings("unchecked")
        Map<String, List<Map<String, Object>>> evidence =
                (Map<String, List<Map<String, Object>>>) result.get("evidence");
        assertThat(evidence.get(GenMetricAttribution.STRUCTURE).get(0).get("item"))
                .isEqualTo("P2-G11 · parseOk");
    }

    /**
     * 「页面能用、但需求没做全」必须单独看见。
     * <p>
     * 真实反例：P2-G01 丢了 10 条断言（3 个接口 + 1 个变量 + 6 个字段），
     * usable=true。按旧实现它一条归因都没有 —— 于是"答错题"从来没进过改进队列，
     * 看板上永远是"结构 96%、一切正常"。
     */
    @Test
    void requirementGapIsCountedSeparatelyFromFailures() {
        Map<String, Object> result = EvalCheckAttribution.aggregate(json("""
                [
                  { "id": "P2-G01", "passed": true, "usable": true,
                    "requirementChecks": { "total": 15, "passed": 5 },
                    "observations": ["api:/neMediumLongPositionOverview/sum",
                                     "field:allElectricityCharge", "var:overviewData"] },
                  { "id": "P2-G04", "passed": true, "usable": true,
                    "requirementChecks": { "total": 6, "passed": 6 }, "observations": [] }
                ]
                """));

        // 不是失败：页面确实能用
        assertThat(result.get("failedCases")).isEqualTo(0);
        // 但要单独计数
        assertThat(result.get("requirementGapCases")).isEqualTo(1);

        @SuppressWarnings("unchecked")
        Map<String, Integer> counts = (Map<String, Integer>) result.get("counts");
        // 接口 / 字段 / 变量都归到"资源"桶，与失败归因共用同一套桶名
        assertThat(counts.get(GenMetricAttribution.RESOURCE)).isEqualTo(3);
    }

    /** 没有 requirementChecks 的老数据不能被算成"需求有缺口" */
    @Test
    void missingRequirementBlockIsNotAGap() {
        Map<String, Object> result = EvalCheckAttribution.aggregate(json("""
                [ { "id": "P2-G07", "passed": true, "usable": true,
                    "observations": ["api:/whatever"] } ]
                """));

        assertThat(result.get("requirementGapCases")).isEqualTo(0);
        @SuppressWarnings("unchecked")
        Map<String, Integer> counts = (Map<String, Integer>) result.get("counts");
        assertThat(counts.get(GenMetricAttribution.RESOURCE)).isEqualTo(0);
    }
}
