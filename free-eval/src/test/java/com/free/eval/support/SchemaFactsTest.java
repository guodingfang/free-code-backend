package com.free.eval.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 事实抽取与资源类动词。
 * <p>
 * 为什么这批测试重要：这些断言原来只存在于 Node 脚本的 {@code evaluate()} 里，
 * **一行测试都没有**。迁移时把它们做成动词，第一次有了可断言的实现——
 * 否则"锁在 JSON 里的判据"和"代码里的实现"谁对，没有任何东西能回答。
 * <p>
 * 另一层价值：下面每个用例都写清了"为什么这条断言值得存在"。
 * 例如 {@code forbidInventedApis} 在拿不到平台清单时必须判通过——
 * 否则资源服务抖一次，整批评测就全红，人就会开始忽略红色。
 */
class SchemaFactsTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode schema(String json) throws Exception {
        return mapper.readTree(json);
    }

    /** 一份最小但完整的页面：搜索表单 + 指标卡 + 图表 + 表格 */
    private JsonNode fullPage() throws Exception {
        return schema("""
                {
                  "apis": {
                    "api_trend": {"id": "api_trend", "url": "/neMediumLongPositionOverview/analysis", "method": "POST"},
                    "api_detail": {"id": "api_detail", "url": "/neMediumLongPositionOverview/details",
                                   "dataSourceCode": "trading_unit_list"}
                  },
                  "dicts": {"trade_cycle": {"dictType": "trade_cycle", "items": []}},
                  "variables": [{"name": "searchParams", "value": {}}],
                  "elementsMap": {
                    "root": {"id": "root", "type": "PageContainer", "config": {}},
                    "sel1": {"id": "sel1", "type": "Select", "parentId": "root",
                             "config": {"api": {"dictType": "trade_cycle", "dictTypeName": "交易周期"},
                                        "style": {"marginBottom": 8}}},
                    "card1": {"id": "card1", "type": "DataCard", "parentId": "root",
                              "config": {"api": {"apiId": "api_detail"},
                                         "props": {"dataField": "totalFee", "title": "持仓总电费"}}},
                    "chart1": {"id": "chart1", "type": "ChartPro", "parentId": "root",
                               "config": {"api": {"apiId": "api_trend"},
                                          "props": {"xField": "timeAxis", "dataField": "",
                                                    "grids": [{"series": [{"type": "bar", "field": "ce"},
                                                                          {"type": "line", "field": "cap"}]}]},
                                          "style": {"borderRadius": 4}}},
                    "table1": {"id": "table1", "type": "TablePro", "parentId": "root",
                               "config": {"props": {"columns": [
                                     {"field": "date", "title": "日期"},
                                     {"field": "ce", "title": "持仓电量"},
                                     {"field": "cap", "title": "持仓加权均价"}]},
                                          "source": "{{ vars.searchParams }}"}}
                  }
                }
                """);
    }

    @Test
    void collectsApiUrlsAndResources() throws Exception {
        SchemaFacts facts = SchemaFacts.of(fullPage());

        assertThat(facts.apiUrls())
                .contains("/neMediumLongPositionOverview/analysis")
                .contains("/neMediumLongPositionOverview/details");
        // 数据源 code 两种写法都要认：apis[].dataSourceCode 与元素 config.api.dataSourceCode
        assertThat(facts.dataSourceCodes()).contains("trading_unit_list");
        // 字典来自 schema.dicts + 元素 config.api.dictType 两处
        assertThat(facts.dictTypes()).contains("trade_cycle");
        // 变量来自 schema.variables + 元素里的 {{ vars.x }} 插值
        assertThat(facts.variableCodes()).contains("searchParams");
    }

    @Test
    void collectsChartGridsSeriesAndStyles() throws Exception {
        SchemaFacts facts = SchemaFacts.of(fullPage());

        assertThat(facts.chartGrids()).isEqualTo(1);
        assertThat(facts.seriesTypes()).containsExactlyInAnyOrder("bar", "line");
        assertThat(facts.styleKeys()).contains("marginBottom", "borderRadius");
        assertThat(facts.columnCount()).isEqualTo(3);
    }

    @Test
    void mentionsFieldAnywhere() throws Exception {
        SchemaFacts facts = SchemaFacts.of(fullPage());

        // 字段可能出现在 dataField / xField / 系列 field / 表格列 field，位置不固定
        assertThat(facts.mentionsField("timeAxis")).isTrue();
        assertThat(facts.mentionsField("totalFee")).isTrue();
        assertThat(facts.mentionsField("ce")).isTrue();
        assertThat(facts.mentionsField("不存在的字段")).isFalse();
    }

    // ---------------------------------------------------------------- 资源类动词

    private SchemaFacts facts() throws Exception {
        return SchemaFacts.of(fullPage());
    }

    private List<CapabilityRuleEngine.Check> run(String checksJson) throws Exception {
        return CapabilityRuleEngine.run(mapper.readTree(checksJson), facts());
    }

    @Test
    void apiContains() throws Exception {
        assertThat(run("""
                [{"verb":"assert.apiContains","urlContains":"/neMediumLongPositionOverview/analysis"}]
                """).get(0).ok()).isTrue();
        assertThat(run("""
                [{"verb":"assert.apiContains","urlContains":"/not/exists"}]
                """).get(0).ok()).isFalse();
    }

    @Test
    void resourceVerbs() throws Exception {
        assertThat(run("""
                [{"verb":"assert.hasDataSource","code":"trading_unit_list"},
                 {"verb":"assert.hasDict","dictType":"trade_cycle"},
                 {"verb":"assert.hasVariable","code":"searchParams"},
                 {"verb":"assert.hasField","field":"timeAxis"},
                 {"verb":"assert.hasStyleKey","key":"borderRadius"}]
                """)).allMatch(CapabilityRuleEngine.Check::ok);

        assertThat(run("""
                [{"verb":"assert.hasDataSource","code":"not_bound"}]
                """).get(0).ok()).isFalse();
    }

    @Test
    void maxChartGrids() throws Exception {
        assertThat(run("[{\"verb\":\"assert.maxChartGrids\",\"max\":1}]").get(0).ok()).isTrue();
        assertThat(run("[{\"verb\":\"assert.maxChartGrids\",\"max\":0}]").get(0).ok()).isFalse();
    }

    /** 拿不到平台清单时必须判通过：否则资源服务抖一下整批评测全红 */
    @Test
    void forbidInventedApisSkipsWhenNoCatalog() throws Exception {
        SchemaFacts facts = facts();
        var checks = CapabilityRuleEngine.run(
                mapper.readTree("[{\"verb\":\"assert.forbidInventedApis\"}]"), facts);

        assertThat(checks.get(0).ok()).isTrue();
        assertThat(checks.get(0).detail()).contains("跳过");
    }

    @Test
    void forbidInventedApisDetectsUnknownUrl() throws Exception {
        SchemaFacts facts = facts();
        // 平台清单里只有 analysis，页面里却还有 details → 后者算编造
        facts.setKnownApiSnippets(List.of("/neMediumLongPositionOverview/analysis"));

        var checks = CapabilityRuleEngine.run(
                mapper.readTree("[{\"verb\":\"assert.forbidInventedApis\"}]"), facts);

        assertThat(checks.get(0).ok()).isFalse();
        assertThat(checks.get(0).detail()).contains("details");
    }

    /** 未知动词一律判失败：宽容会让拼错的规则静默变成"永远通过" */
    @Test
    void unknownVerbFails() throws Exception {
        var checks = run("[{\"verb\":\"assert.notARealVerb\"}]");
        assertThat(checks.get(0).ok()).isFalse();
        assertThat(checks.get(0).detail()).contains("未知动词");
    }

    /** 动词白名单要覆盖 run() 支持的全部动词，否则保存规则时会被误拒 */
    @Test
    void verbsWhitelistMatchesImplementation() {
        assertThat(CapabilityRuleEngine.verbs()).hasSize(20)
                .contains("assert.hasType", "assert.apiContains", "assert.forbidInventedApis");
    }

    /** runAll 遇到用例声明的能力标签在库里不存在时，必须暴露而不是静默跳过 */
    @Test
    void runAllReportsMissingCapability() throws Exception {
        Map<String, List<CapabilityRuleEngine.Check>> result = CapabilityRuleEngine.runAll(
                mapper.readTree("{}"), List.of("filter"), facts());

        assertThat(result).containsKey("filter");
        assertThat(result.get("filter").get(0).ok()).isFalse();
        assertThat(result.get("filter").get(0).detail()).contains("没有这个标签");
    }
}
