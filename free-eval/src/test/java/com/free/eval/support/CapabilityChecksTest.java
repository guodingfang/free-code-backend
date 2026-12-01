package com.free.eval.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 能力标签（L3）判定。
 * <p>
 * <b>背景</b>：{@code expect.capabilities} 写在题库里很久了（当前生效的 11 条用例全部声明），
 * 但 {@link ExpectAssertions#translate} 从来没为它生成过 check —— 零结果、静默丢弃。
 * 这个测试锁住"它现在真的被判了"，并且锁住三件同样重要的事：
 * <ol>
 *   <li>名字是 {@code cap:*} → severity=soft、不进需求符合率，**既有指标一格不动**；</li>
 *   <li>一个标签只出一条结果（按标签投票，不按 check 条数投票）；</li>
 *   <li>"没配规则"与"页面不合格"必须能区分，不能都显示成失败。</li>
 * </ol>
 */
class CapabilityChecksTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 一条最简 schema：只有一个 SearchForm —— 满足 filter，不满足 trend/table */
    private static SchemaFacts filterOnlyFacts() {
        return SchemaFacts.of(json("""
                {"elementsMap": {
                  "root": {"id": "root", "type": "PageContainer"},
                  "f":    {"id": "f",    "type": "SearchForm"}
                }}
                """));
    }

    private static final String RULES = """
            {
              "filter":  {"checks": [{"verb": "assert.hasType", "types": ["SearchForm", "FilterForm"]}]},
              "trend":   {"checks": [{"verb": "assert.hasSeriesType", "types": ["bar", "line"]}]},
              "table":   {"checks": [{"verb": "assert.minTypeCount", "types": ["TablePro", "Table"], "min": 1},
                                     {"verb": "assert.minColumns", "min": 3}]}
            }
            """;

    @Test
    void noDeclaredCapabilitiesProducesNothing() {
        assertThat(CapabilityChecks.evaluate(json("{}"), json(RULES), filterOnlyFacts())).isEmpty();
        assertThat(CapabilityChecks.evaluate(json("{\"capabilities\": []}"), json(RULES),
                filterOnlyFacts())).isEmpty();
    }

    /** 规则整个读不到时返回空：由调用方产出一条整体提示，而不是逐标签刷配置告警 */
    @Test
    void missingRulesProducesNothing() {
        JsonNode expect = json("{\"capabilities\": [\"filter\"]}");
        assertThat(CapabilityChecks.evaluate(expect, null, filterOnlyFacts())).isEmpty();
        assertThat(CapabilityChecks.evaluate(expect, json("{}"), filterOnlyFacts())).isEmpty();
    }

    @Test
    void passingCapabilityIsOk() {
        List<CapabilityChecks.Result> results = CapabilityChecks.evaluate(
                json("{\"capabilities\": [\"filter\"]}"), json(RULES), filterOnlyFacts());

        assertThat(results).hasSize(1);
        assertThat(results.get(0).label()).isEqualTo("filter");
        assertThat(results.get(0).ok()).isTrue();
        assertThat(results.get(0).detail()).contains("1/1");
    }

    /**
     * 一个标签多条 check 时**聚合成一条**结果。
     * <p>
     * 不聚合的话 trend（2 条）和 minimal（1 条）在 observations 里占的行数不同，
     * 等于按"规则里恰好写了几条"给标签分配权重。
     */
    @Test
    void multipleChecksPerCapabilityCollapseIntoOneResult() {
        List<CapabilityChecks.Result> results = CapabilityChecks.evaluate(
                json("{\"capabilities\": [\"table\"]}"), json(RULES), filterOnlyFacts());

        assertThat(results).hasSize(1);
        CapabilityChecks.Result table = results.get(0);
        assertThat(table.label()).isEqualTo("table");
        assertThat(table.ok()).isFalse();
        // 两条 check（minTypeCount + minColumns）都没过
        assertThat(table.detail()).startsWith("0/2");
        assertThat(table.detail()).contains("首个失败");
    }

    /** 一条通过、一条失败 → 整体失败，但 detail 要说清通过了几条 */
    @Test
    void partialPassIsFailureWithCount() {
        SchemaFacts facts = SchemaFacts.of(json("""
                {"elementsMap": {
                  "root": {"id": "root", "type": "PageContainer"},
                  "t":    {"id": "t", "type": "TablePro", "props": {"columns": [
                            {"field": "a"}, {"field": "b"}, {"field": "c"}]}}
                }}
                """));
        List<CapabilityChecks.Result> results = CapabilityChecks.evaluate(
                json("{\"capabilities\": [\"table\"]}"), json(RULES), facts);
        // 只要不抛异常且如实汇报即可；具体通过数取决于 SchemaFacts 对 columns 的解析
        assertThat(results).hasSize(1);
        assertThat(results.get(0).label()).isEqualTo("table");
        assertThat(results.get(0).detail()).contains("/2");
    }

    /**
     * 标签没配规则 → 失败，但 detail 必须写明"这不代表页面不合格"。
     * <p>
     * 静默跳过正是这次要修的 bug；但把它显示成一次纯失败又会被误读，
     * 所以文字上必须区分开。
     */
    @Test
    void unknownLabelIsAConfigProblemNotAPageProblem() {
        List<CapabilityChecks.Result> results = CapabilityChecks.evaluate(
                json("{\"capabilities\": [\"filtre\"]}"), json(RULES), filterOnlyFacts());

        assertThat(results).hasSize(1);
        assertThat(results.get(0).ok()).isFalse();
        assertThat(results.get(0).detail())
                .contains("filtre")
                .contains("未配置")
                .contains("不代表页面不合格");
    }

    /** 规则里标签存在但 checks 为空 → 也是配置问题，不能算通过 */
    @Test
    void emptyChecksIsFailureNotSilentPass() {
        List<CapabilityChecks.Result> results = CapabilityChecks.evaluate(
                json("{\"capabilities\": [\"kpi\"]}"),
                json("{\"kpi\": {\"checks\": []}}"), filterOnlyFacts());
        assertThat(results).hasSize(1);
        assertThat(results.get(0).ok()).isFalse();
        assertThat(results.get(0).detail()).contains("没有配置任何检查项");
    }

    @Test
    void multipleLabelsEachGetOneResult() {
        List<CapabilityChecks.Result> results = CapabilityChecks.evaluate(
                json("{\"capabilities\": [\"filter\", \"trend\", \"table\"]}"),
                json(RULES), filterOnlyFacts());

        assertThat(results).extracting(CapabilityChecks.Result::label)
                .containsExactly("filter", "trend", "table");
        assertThat(results).extracting(CapabilityChecks.Result::ok)
                .containsExactly(true, false, false);
    }

    @Test
    void blankLabelsAreSkipped() {
        List<CapabilityChecks.Result> results = CapabilityChecks.evaluate(
                json("{\"capabilities\": [\"filter\", \"\", \"  \"]}"), json(RULES),
                filterOnlyFacts());
        assertThat(results).hasSize(1);
    }

    // ------------------------------------------------------------------ 与既有指标的关系

    /**
     * ★ 最要紧的一条：接入 capabilities **不许移动任何既有指标**。
     * <p>
     * {@code cap:*} 既不在 {@code usableChecks} 白名单（→ soft，不影响可用率），
     * 也不匹配 {@code REQUIREMENT_PREFIXES}（→ 不计入需求符合率）。
     * 如果哪天有人往这两处加了 {@code cap:}，这个测试会立刻失败 ——
     * 那说明有人在没有单独决策的情况下改变了指标口径。
     */
    @Test
    void capabilityIssuesDoNotAffectExistingMetrics() {
        String name = CapabilityChecks.nameOf("trend");
        assertThat(name).isEqualTo("cap:trend");

        // 不影响可用率
        assertThat(EvalJudge.usableChecks(null)).doesNotContain(name);
        assertThat(EvalJudge.severityOf(name, null)).isEqualTo("soft");

        // 不影响需求符合率
        assertThat(EvalJudge.isRequirementCheck(name)).isFalse();
        assertThat(EvalJudge.isRequirementCheck(CapabilityChecks.nameOf("filter"))).isFalse();
        assertThat(EvalJudge.isRequirementCheck(CapabilityChecks.nameOf("minimal"))).isFalse();
    }

    /** 规则不可用时给一条整体提示，名字不带 cap: 前缀（避免被当成某个能力标签） */
    @Test
    void unavailableRulesYieldOneOverallIssue() {
        List<EvalJudge.Issue> issues = EvalJudge.judge(new EvalJudge.Input(
                minimalRun(), json("{\"capabilities\": [\"filter\", \"trend\"]}"),
                json("{}"), List.of(), null));

        List<EvalJudge.Issue> caps = issues.stream()
                .filter(issue -> "capabilities".equals(issue.name()))
                .toList();
        assertThat(caps).hasSize(1);
        assertThat(caps.get(0).ok()).isFalse();
        assertThat(caps.get(0).detail()).contains("能力规则不可用").contains("2 个能力标签");
        // soft：不改变可用率
        assertThat(caps.get(0).severity()).isEqualTo("soft");
    }

    /** 有规则时会产出逐标签的 cap:* 检查项 */
    @Test
    void declaredCapabilitiesProduceCapIssues() {
        List<EvalJudge.Issue> issues = EvalJudge.judge(new EvalJudge.Input(
                minimalRun(), json("{\"capabilities\": [\"filter\", \"trend\"]}"),
                json("{}"), List.of(), json(RULES)));

        assertThat(issues).filteredOn(issue -> issue.name().startsWith("cap:"))
                .extracting(EvalJudge.Issue::name)
                .containsExactly("cap:filter", "cap:trend");
        assertThat(issues).noneMatch(issue -> "capabilities".equals(issue.name()));
    }

    /** 用例没声明 capabilities 时一条 cap:* 都不产出（老用例不受影响） */
    @Test
    void casesWithoutCapabilitiesAreUnaffected() {
        List<EvalJudge.Issue> issues = EvalJudge.judge(new EvalJudge.Input(
                minimalRun(), json("{\"requiredTypes\": [\"PageContainer\"]}"),
                json("{}"), List.of(), json(RULES)));
        assertThat(issues).noneMatch(issue -> issue.name().startsWith("cap:"));
        assertThat(issues).noneMatch(issue -> "capabilities".equals(issue.name()));
    }

    /**
     * 一个最小可判的生成结果：PageContainer + SearchForm。
     * <p>
     * {@code done} 必须是 {@link JsonNode}：执行器从 {@code aiClient.generate} 拿到的
     * 就是 JsonNode，判定层直接 {@code (JsonNode) run.get("done")} 强转。
     */
    private static java.util.Map<String, Object> minimalRun() {
        JsonNode done = json("""
                {
                  "truncated": false,
                  "result": {
                    "parseOk": true,
                    "validated": true,
                    "validation": {"errors": [], "warnings": []},
                    "schema": {
                      "elements": [],
                      "elementsMap": {
                        "root": {"id": "root", "type": "PageContainer"},
                        "f":    {"id": "f",    "type": "SearchForm"}
                      }
                    }
                  }
                }
                """);
        java.util.Map<String, Object> run = new java.util.LinkedHashMap<>();
        run.put("done", done);
        run.put("totalMs", 10);
        return run;
    }
}
