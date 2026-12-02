package com.free.eval.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.common.schema.ExpectDeriver;
import com.free.common.schema.SchemaDiff;
import com.free.common.schema.SchemaFacts;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 派生结果与「合法键表」的一致性。
 * <p>
 * 这个测试必须放在 free-eval：{@code ExpectKeys} 在这里，
 * 而 {@code ExpectDeriver} 在 free-common（候选生成与判定两边共用同一套规则）。
 * <p>
 * 它锁的是一件很隐蔽的事：**派生出一个未知键，等于写了一条永远不会被消费的断言** ——
 * 页面上看起来"这题要求了 X"，实际判定时那条根本不存在。这种错没有任何症状。
 */
class DerivedExpectKeysTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static SchemaFacts facts(String json) {
        try {
            return SchemaFacts.of(MAPPER.readTree(json));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 一份"什么都有"的最终版，尽量让派生覆盖到所有分支 */
    private static final String AI_SCHEMA = """
            {"elementsMap": {
              "root": {"id": "root", "type": "PageContainer"},
              "sf":   {"id": "sf", "type": "SearchForm", "parentId": "root"},
              "sel":  {"id": "sel", "type": "Select", "parentId": "sf",
                        "config": {"api": {"dictType": "trade_cycle"}}},
              "card1": {"id": "card1", "type": "DataCard", "parentId": "root",
                         "config": {"api": {"apiId": "api_sum", "dataSourceCode": "ds_trade"}}},
              "table": {"id": "table", "type": "TablePro", "parentId": "root",
                         "config": {"props": {"columns": [
                            {"field": "a"}, {"field": "b"}, {"field": "c"}]},
                            "api": {"apiId": "api_detail"}}},
              "chart": {"id": "chart", "type": "ChartPro", "parentId": "root",
                         "config": {"props": {"grids": [{}, {}],
                            "series": [{"type": "bar"}, {"type": "line"}]},
                            "api": {"apiId": "api_trend"}}},
              "btn1":  {"id": "btn1", "type": "Button", "parentId": "root"},
              "btn2":  {"id": "btn2", "type": "Button", "parentId": "root"}
            },
            "variables": [{"name": "searchParams", "defaultValue": {}}]}
            """;

    private static final String FINAL_SCHEMA = """
            {"elementsMap": {
              "root": {"id": "root", "type": "PageContainer"},
              "sf":   {"id": "sf", "type": "SearchForm", "parentId": "root"},
              "sel":  {"id": "sel", "type": "Select", "parentId": "sf",
                        "config": {"api": {"dictType": "trade_cycle"}}},
              "card1": {"id": "card1", "type": "DataCard", "parentId": "root",
                         "config": {"api": {"apiId": "api_sum", "dataSourceCode": "ds_trade"}}},
              "table": {"id": "table", "type": "TablePro", "parentId": "root",
                         "config": {"props": {"columns": [
                            {"field": "a"}, {"field": "b"}, {"field": "c"},
                            {"field": "d"}, {"field": "e"}]},
                            "api": {"apiId": "api_detail"}}},
              "chart": {"id": "chart", "type": "ChartPro", "parentId": "root",
                         "config": {"props": {"grids": [{}],
                            "series": [{"type": "line"}]},
                            "api": {"apiId": "api_trend"}}},
              "p":    {"id": "p", "type": "Pagination", "parentId": "root"}
            },
            "variables": [{"name": "searchParams", "defaultValue": {}}]}
            """;

    /** ★ 派生出的每个键都必须是合法键，且不能是已退役的键 */
    @Test
    void derivedKeysAreAllLive() {
        SchemaFacts ai = facts(AI_SCHEMA);
        SchemaFacts fin = facts(FINAL_SCHEMA);
        ObjectNode expect = ExpectDeriver.derive(fin, SchemaDiff.of(ai, fin)).expect();

        assertThat(expect.size()).as("派生结果不该是空的").isGreaterThan(0);
        var keys = expect.fieldNames();
        while (keys.hasNext()) {
            String key = keys.next();
            assertThat(ExpectKeys.isKnown(key))
                    .as("派生出了未知 expect 键 %s —— 它不会被任何代码消费，等于假断言", key)
                    .isTrue();
            assertThat(ExpectKeys.isDead(key))
                    .as("派生出了已退役的键 %s（退役原因见 ExpectKeys.DEAD）", key)
                    .isFalse();
        }
    }

    /** 已退役的四个键绝不能出现在派生结果里 */
    @Test
    void neverDerivesRetiredKeys() {
        SchemaFacts ai = facts(AI_SCHEMA);
        SchemaFacts fin = facts(FINAL_SCHEMA);
        ObjectNode expect = ExpectDeriver.derive(fin, SchemaDiff.of(ai, fin)).expect();

        for (String retired : new String[]{"capabilities", "minSelectOptions",
                "requiredStyleKeys", "maxWarnings"}) {
            assertThat(expect.has(retired))
                    .as("派生出了已退役的键 %s", retired)
                    .isFalse();
        }
    }

    /**
     * 端到端：派生出的 expect 交给 {@link ExpectAssertions#translate} 后
     * 必须真的产出检查项。
     * <p>
     * 这一条比"键名合法"更强：名字对但 translate 不认，照样是假断言。
     */
    @Test
    void derivedExpectProducesRealChecks() {
        SchemaFacts ai = facts(AI_SCHEMA);
        SchemaFacts fin = facts(FINAL_SCHEMA);
        ObjectNode expect = ExpectDeriver.derive(fin, SchemaDiff.of(ai, fin)).expect();

        var checks = ExpectAssertions.translate(expect, java.util.List.of());
        assertThat(checks).as("派生出的 expect 没产出任何检查项").isNotEmpty();

        // 每条派生出的"有实质内容"的键都该有对应检查项
        long distinct = checks.stream().map(ExpectAssertions.NamedCheck::name).distinct().count();
        assertThat(distinct).isGreaterThanOrEqualTo(3);
    }

    /** 手搭页面（无 diff）派生的正向断言同样要是真断言 */
    @Test
    void manualDerivationAlsoProducesRealChecks() {
        ObjectNode expect = ExpectDeriver.derive(facts(FINAL_SCHEMA), null).expect();
        var checks = ExpectAssertions.translate(expect, java.util.List.of());
        assertThat(checks).isNotEmpty();
    }
}
