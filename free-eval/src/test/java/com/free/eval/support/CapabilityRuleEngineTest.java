package com.free.eval.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 能力规则引擎：动词求值。
 * <p>
 * 这套测试的价值不只是防回归，更重要的是**它就是规则库的说明书**：
 * 想知道某个 verb 的参数语义，看这里的用例比看实现快。
 */
class CapabilityRuleEngineTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private JsonNode json(String raw) {
        try {
            return objectMapper.readTree(raw);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 一个含筛选 + 指标卡 + 图表 + 表格的最小 schema */
    private SchemaFacts sampleFacts() {
        return SchemaFacts.of(json("""
                {
                  "elementsMap": {
                    "root": { "id": "root", "type": "PageContainer" },
                    "sf":   { "id": "sf", "type": "SearchForm", "parentId": "root" },
                    "sel":  { "id": "sel", "type": "Select", "parentId": "sf",
                              "config": { "props": {}, "api": { "dictType": "trade_cycle" } } },
                    "c1":   { "id": "c1", "type": "DataCard", "parentId": "root" },
                    "c2":   { "id": "c2", "type": "DataCard", "parentId": "root" },
                    "ch":   { "id": "ch", "type": "ChartPro", "parentId": "root",
                              "config": { "props": { "series": [ { "type": "bar" }, { "type": "line" } ] } } },
                    "tb":   { "id": "tb", "type": "TablePro", "parentId": "root",
                              "config": { "props": { "columns": [
                                 { "field": "a" }, { "field": "b" }, { "field": "c" }, { "field": "d" } ] } } }
                  }
                }
                """));
    }

    @Test
    void hasTypePassesWhenEnoughMatches() {
        var checks = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.hasType", "types": ["SearchForm","FilterForm"], "min": 1 } ]
                        """), sampleFacts());
        assertThat(checks).hasSize(1);
        assertThat(checks.get(0).ok()).isTrue();
    }

    /** 少一个组件就判失败：能力断言的意义就是"该有的必须有" */
    @Test
    void hasTypeFailsWhenTypeMissing() {
        var checks = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.hasType", "types": ["Pagination"], "min": 1 } ]
                        """), sampleFacts());
        assertThat(checks.get(0).ok()).isFalse();
    }

    @Test
    void minAndMaxTypeCount() {
        var ok = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.minTypeCount", "types": ["DataCard"], "min": 2 } ]
                        """), sampleFacts());
        assertThat(ok.get(0).ok()).isTrue();

        var fail = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.maxTypeCount", "types": ["DataCard"], "max": 1 } ]
                        """), sampleFacts());
        assertThat(fail.get(0).ok()).isFalse();
    }

    @Test
    void forbidType() {
        var present = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.forbidType", "types": ["TablePro"] } ]
                        """), sampleFacts());
        assertThat(present.get(0).ok()).isFalse();

        var absent = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.forbidType", "types": ["Button"] } ]
                        """), sampleFacts());
        assertThat(absent.get(0).ok()).isTrue();
    }

    @Test
    void seriesType() {
        var required = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.hasSeriesType", "types": ["bar","line"] } ]
                        """), sampleFacts());
        assertThat(required.get(0).ok()).isTrue();

        // column 是最典型的错法（契约要 bar+line，模型给 column+bar）
        var forbidden = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.forbidSeriesType", "types": ["column"] } ]
                        """), sampleFacts());
        assertThat(forbidden.get(0).ok()).isTrue();
    }

    @Test
    void columnsAndSelectOptions() {
        var columns = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.minColumns", "min": 3 },
                          { "verb": "assert.maxColumns", "max": 8 } ]
                        """), sampleFacts());
        assertThat(columns.get(0).ok()).isTrue();
        assertThat(columns.get(1).ok()).isTrue();

        // 下拉的选项来源：apiId / dictType / dataList 任一即可，不点具体资源
        var select = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.minSelectOptions", "min": 1 } ]
                        """), sampleFacts());
        assertThat(select.get(0).ok()).isTrue();
    }

    /** 标签页必须两层嵌套：Tabs > TabPanelPage，且不允许摊平到 PageContainer 下 */
    @Test
    void tabsNesting() {
        SchemaFacts nested = SchemaFacts.of(json("""
                {
                  "elementsMap": {
                    "root": { "id": "root", "type": "PageContainer" },
                    "tabs": { "id": "tabs", "type": "Tabs", "parentId": "root" },
                    "p1":   { "id": "p1", "type": "TabPanelPage", "parentId": "tabs" }
                  }
                }
                """));
        var ok = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.childRule", "parent": "Tabs", "child": "TabPanelPage" },
                          { "verb": "assert.forbidFlat", "parent": "PageContainer", "child": "TabPanelPage" } ]
                        """), nested);
        assertThat(ok.get(0).ok()).isTrue();
        assertThat(ok.get(1).ok()).isTrue();

        SchemaFacts flat = SchemaFacts.of(json("""
                {
                  "elementsMap": {
                    "root": { "id": "root", "type": "PageContainer" },
                    "p1":   { "id": "p1", "type": "TabPanelPage", "parentId": "root" }
                  }
                }
                """));
        var bad = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.childRule", "parent": "Tabs", "child": "TabPanelPage" },
                          { "verb": "assert.forbidFlat", "parent": "PageContainer", "child": "TabPanelPage" } ]
                        """), flat);
        assertThat(bad.get(0).ok()).isFalse();
        assertThat(bad.get(1).ok()).isFalse();
    }

    /**
     * 数据绑定：只看有没有绑，不看绑的是哪个 —— 资源名不该进判据。
     * <p>
     * ⚠️ 这条曾经是坏的：`SchemaFacts.boundDataComponents` 只声明过、从未赋值，
     * 于是 `hasBinding` 恒判失败（0/x）。"代码在但不工作"比没有更糟——
     * 它会让所有带 dataBound 标签的用例永远红着，而没人看得出为什么。
     */
    @Test
    void hasBindingDetectsBoundDataSource() {
        SchemaFacts facts = SchemaFacts.of(json("""
                {
                  "elementsMap": {
                    "root": { "id": "root", "type": "PageContainer" },
                    "c1":   { "id": "c1", "type": "DataCard", "parentId": "root",
                              "config": { "props": {}, "api": { "apiId": "any-id" } } }
                  }
                }
                """));
        facts.markDataComponents(Set.of("DataCard"));

        // 唯一的数据组件绑了接口 → 通过（具体是哪个接口不重要）
        assertThat(facts.boundDataComponents()).isEqualTo(1);
        var checks = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.hasBinding" } ]
                        """), facts);
        assertThat(checks.get(0).ok()).isTrue();
    }

    /** 三个数据组件只绑了一个：仍算未达标 —— 另一半还是空壳 */
    @Test
    void hasBindingRequiresEveryDataComponentBound() {
        SchemaFacts facts = SchemaFacts.of(json("""
                {
                  "elementsMap": {
                    "root": { "id": "root", "type": "PageContainer" },
                    "c1":   { "id": "c1", "type": "DataCard", "parentId": "root",
                              "config": { "props": {}, "api": { "dictType": "trade_cycle" } } },
                    "c2":   { "id": "c2", "type": "DataCard", "parentId": "root",
                              "config": { "props": {} } },
                    "c3":   { "id": "c3", "type": "DataCard", "parentId": "root",
                              "config": { "props": {} } }
                  }
                }
                """));
        facts.markDataComponents(Set.of("DataCard"));

        assertThat(facts.dataComponents()).isEqualTo(3);
        assertThat(facts.boundDataComponents()).isEqualTo(1);

        var all = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.hasBinding", "scope": "dataComponents" } ]
                        """), facts);
        assertThat(all.get(0).ok()).isFalse();

        // 不限 scope 时"至少有一个"就够：页面还能看，只是不完整
        var any = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.hasBinding" } ]
                        """), facts);
        assertThat(any.get(0).ok()).isTrue();
    }

    /** 完全没有数据组件（静态页）：绑定断言视为通过，不该因为"没有可绑的东西"而红 */
    @Test
    void hasBindingPassesOnStaticPage() {
        SchemaFacts facts = SchemaFacts.of(json("""
                {
                  "elementsMap": {
                    "root": { "id": "root", "type": "PageContainer" }
                  }
                }
                """));
        facts.markDataComponents(Set.of("DataCard"));

        var checks = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.hasBinding", "scope": "dataComponents" } ]
                        """), facts);
        assertThat(checks.get(0).ok()).isTrue();
        assertThat(facts.dataComponents()).isZero();
    }

    /** 四种来源都算绑定：接口 / 字典 / 静态列表 / 变量插值 */
    @Test
    void hasBindingAcceptsAllFourSourceKinds() {
        SchemaFacts facts = SchemaFacts.of(json("""
                {
                  "elementsMap": {
                    "a": { "id": "a", "type": "DataCard",
                           "config": { "props": {}, "api": { "apiId": "x" } } },
                    "b": { "id": "b", "type": "TablePro",
                           "config": { "props": { "columns": [] }, "api": { "dictType": "d" } } },
                    "c": { "id": "c", "type": "List",
                           "config": { "props": { "dataList": [ { "v": 1 } ] } } },
                    "d": { "id": "d", "type": "ChartPro",
                           "config": { "props": { "title": "{{ vars.title }}" } } }
                  }
                }
                """));
        facts.markDataComponents(Set.of("DataCard", "TablePro", "List", "ChartPro"));

        assertThat(facts.dataComponents()).isEqualTo(4);
        assertThat(facts.boundDataComponents()).isEqualTo(4);
    }

    /**
     * 未知动词必须判失败。
     * <p>
     * 这条是本引擎最重要的行为：如果未知动词被忽略（判通过），
     * 一次拼错就会让整条能力断言静默失效——页面显示全绿，实际什么都没测。
     */
    @Test
    void unknownVerbFailsLoudly() {
        var checks = CapabilityRuleEngine.run(
                json("""
                        [ { "verb": "assert.typoVerb", "types": ["DataCard"] } ]
                        """), sampleFacts());
        assertThat(checks.get(0).ok()).isFalse();
        assertThat(checks.get(0).detail()).contains("未知动词");
    }

    /** 用例声明了库里没有的能力标签：必须暴露，不能静默跳过 */
    @Test
    void missingCapabilityIsReported() {
        JsonNode rules = json("""
                { "filter": { "checks": [ { "verb": "assert.hasType", "types": ["SearchForm"], "min": 1 } ] } }
                """);
        Map<String, List<CapabilityRuleEngine.Check>> result =
                CapabilityRuleEngine.runAll(rules, List.of("filter", "tabs"), sampleFacts());
        assertThat(result.get("filter")).allMatch(CapabilityRuleEngine.Check::ok);
        assertThat(result.get("tabs")).hasSize(1);
        assertThat(result.get("tabs").get(0).ok()).isFalse();
        assertThat(result.get("tabs").get(0).detail()).contains("没有这个标签");
    }

    @Test
    void allPassedTreatsNullAsPass() {
        assertThat(CapabilityRuleEngine.allPassed(null)).isTrue();
        assertThat(CapabilityRuleEngine.allPassed(List.of())).isTrue();
    }
}
