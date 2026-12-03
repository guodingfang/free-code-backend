package com.free.common.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 断言派生。
 * <p>
 * <b>这一层的验收标准只有一条</b>：不能把「观测到」当成「要求」。
 * <ul>
 *   <li>人删掉的组件 → {@code forbiddenTypes}（强信号，自动）</li>
 *   <li>人补上/最终版有的组件 → {@code requiredTypes} / {@code requiredAnyTypes}（强信号，自动）</li>
 *   <li>数量（几个指标卡、几列）→ <b>写进 expect 但标「需人确认」</b></li>
 *   <li>最终版里"只是没有"某组件 → <b>不能</b>派生成 forbidden（可能只是这次没提）</li>
 * </ul>
 */
class ExpectDeriverTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static SchemaFacts facts(String json) {
        try {
            return SchemaFacts.of(MAPPER.readTree(json));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** AI 初稿：容器 + 筛选 + 表格 + 3 个 Button + 1 个图表 */
    private static final String AI_SCHEMA = """
            {"elementsMap": {
              "root": {"id": "root", "type": "PageContainer"},
              "f":    {"id": "f",    "type": "SearchForm"},
              "t":    {"id": "t",    "type": "TablePro", "config": {"props": {"columns": [
                        {"field": "a"}, {"field": "b"}, {"field": "c"}]}}},
              "c":    {"id": "c",    "type": "ChartPro", "config": {"props": {"grids": [{}]},
                        "api": {"apiId": "api_trend"}}},
              "b1":   {"id": "b1",   "type": "Button"},
              "b2":   {"id": "b2",   "type": "Button"}
            }}
            """;

    /** 最终版：删光 Button、加 Pagination、表格 5 列 */
    private static final String FINAL_SCHEMA = """
            {"elementsMap": {
              "root": {"id": "root", "type": "PageContainer"},
              "f":    {"id": "f",    "type": "SearchForm"},
              "t":    {"id": "t",    "type": "TablePro", "config": {"props": {"columns": [
                        {"field": "a"}, {"field": "b"}, {"field": "c"},
                        {"field": "d"}, {"field": "e"}]}}},
              "c":    {"id": "c",    "type": "ChartPro", "config": {"props": {"grids": [{}]},
                        "api": {"apiId": "api_trend"}}},
              "p":    {"id": "p",    "type": "Pagination"}
            }}
            """;

    private static ExpectDeriver.Derived deriveFull() {
        SchemaFacts ai = facts(AI_SCHEMA);
        SchemaFacts fin = facts(FINAL_SCHEMA);
        return ExpectDeriver.derive(fin, SchemaDiff.of(ai, fin));
    }

    /**
     * ★ 最要紧的一条：人删掉的组件必须派生成 forbiddenTypes。
     * <p>
     * 这是"不该有什么"的**唯一**来源 —— 单个成功样本永远推不出它。
     */
    @Test
    void removedTypesBecomeForbidden() {
        ExpectDeriver.Derived derived = deriveFull();
        ObjectNode expect = derived.expect();

        assertThat(expect.has("forbiddenTypes")).isTrue();
        assertThat(expect.get("forbiddenTypes").toString()).contains("Button");
        // note 必须说清是"人删掉了"，否则审核时看不出依据
        assertThat(derived.notes().get("forbiddenTypes").asText())
                .contains("AI 初稿里有 Button")
                .contains("全部删除");
    }

    /**
     * 最终版里"只是没有"某组件，**不能**派生成 forbidden。
     * <p>
     * 这个场景与上一条的区别是：AI 初稿里也没有它，说明是"这次没提"，不是"人明确删了"。
     */
    @Test
    void merelyAbsentTypesDoNotBecomeForbidden() {
        // 两份都没有 Button
        String noButton = """
                {"elementsMap": {
                  "root": {"id": "root", "type": "PageContainer"},
                  "f":    {"id": "f",    "type": "SearchForm"}
                }}
                """;
        ExpectDeriver.Derived derived = ExpectDeriver.derive(
                facts(noButton), SchemaDiff.of(facts(noButton), facts(noButton)));

        assertThat(derived.expect().has("forbiddenTypes")).isFalse();
    }

    /** 等价组：ChartPro 在图表族里 → 派生 requiredAnyTypes 而不是绑死 ChartPro */
    @Test
    void groupedTypesUseAnyTypesNotExactType() {
        ExpectDeriver.Derived derived = deriveFull();
        ObjectNode expect = derived.expect();

        assertThat(expect.has("requiredAnyTypes")).isTrue();
        String any = expect.get("requiredAnyTypes").toString();
        assertThat(any).contains("ChartPro").contains("LineChart").contains("BarChart");
        // 图表族里的组件不该再单独出现在 requiredTypes
        if (expect.hasNonNull("requiredTypes")) {
            assertThat(expect.get("requiredTypes").toString()).doesNotContain("ChartPro");
        }
        assertThat(derived.notes().get("requiredAnyTypes").asText())
                .contains("等价组").contains("不绑死");
    }

    /** 单例组件（不在任何等价组的）直接进 requiredTypes */
    @Test
    void singletonTypesGoToRequiredTypes() {
        ExpectDeriver.Derived derived = deriveFull();
        String required = derived.expect().hasNonNull("requiredTypes")
                ? derived.expect().get("requiredTypes").toString() : "";
        assertThat(required).contains("PageContainer").contains("Pagination");
    }

    /**
     * ★ 数量类必须标「需人确认」。
     * <p>
     * 观测到 3 个指标卡不代表需求要求 3 个 —— 这个人可能恰好放了 3 个。
     * 派生它（否则人要从头填）但必须标出来。
     */
    @Test
    void countAssertionsAreFlaggedForConfirm() {
        ExpectDeriver.Derived derived = deriveFull();
        ObjectNode expect = derived.expect();

        assertThat(expect.hasNonNull("minTableColumns")).isTrue();
        assertThat(expect.get("minTableColumns").asInt()).isEqualTo(5);
        assertThat(derived.needsConfirm()).contains("minTableColumns");
        assertThat(derived.notes().get("minTableColumns").asText()).contains("需确认");
    }

    /**
     * maxChartGrids 只在人**删过**网格时才派生。
     * <p>
     * 样本恰好 1 个网格不代表只许 1 个 —— 那是最容易把新题变成"永远不过"的错误派生。
     */
    @Test
    void maxChartGridsOnlyWhenGridsWereRemoved() {
        // 本例没有删网格 → 不该有上限，且要在 gaps 里说明原因
        ExpectDeriver.Derived derived = deriveFull();
        assertThat(derived.expect().has("maxChartGrids")).isFalse();
        assertThat(String.join("", derived.gaps())).contains("图表网格").contains("没有派生");

        // 造一个"人删了网格"的场景
        String twoGrids = """
                {"elementsMap": {
                  "root": {"id": "root", "type": "PageContainer"},
                  "c":    {"id": "c", "type": "ChartPro", "config": {"props": {"grids": [{}, {}]}}}
                }}
                """;
        String oneGrid = """
                {"elementsMap": {
                  "root": {"id": "root", "type": "PageContainer"},
                  "c":    {"id": "c", "type": "ChartPro", "config": {"props": {"grids": [{}]}}}
                }}
                """;
        ExpectDeriver.Derived deleted = ExpectDeriver.derive(
                facts(oneGrid), SchemaDiff.of(facts(twoGrids), facts(oneGrid)));
        assertThat(deleted.expect().hasNonNull("maxChartGrids")).isTrue();
        assertThat(deleted.expect().get("maxChartGrids").asInt()).isEqualTo(1);
        assertThat(deleted.needsConfirm()).contains("maxChartGrids");
        assertThat(deleted.notes().get("maxChartGrids").asText()).contains("删掉了");
    }

    /** 手搭页面（无 diff）：只能派生正向断言，且必须在 gaps 里说清为什么没有 negative */
    @Test
    void manualSampleCannotDeriveNegatives() {
        ExpectDeriver.Derived derived = ExpectDeriver.derive(facts(FINAL_SCHEMA), null);

        assertThat(derived.expect().has("forbiddenTypes")).isFalse();
        assertThat(derived.expect().has("forbiddenSeriesTypes")).isFalse();
        // 正向的仍然要有
        assertThat(derived.expect().has("requiredAnyTypes")).isTrue();
        assertThat(String.join("", derived.gaps()))
                .contains("手搭页面").contains("无法派生");
    }

    /** 固定项：零错误 + 禁编造接口，每题都该有 */
    @Test
    void fixedAssertionsAlwaysPresent() {
        ExpectDeriver.Derived derived = deriveFull();
        assertThat(derived.expect().get("maxErrors").asInt()).isZero();
        assertThat(derived.expect().get("forbidInventedApis").asBoolean()).isTrue();
        assertThat(derived.notes().has("maxErrors")).isTrue();
        assertThat(derived.notes().has("forbidInventedApis")).isTrue();
    }

    /** 接口断言只取路径末段：写全 URL 等于把模块前缀绑进题里，换环境就失效 */
    @Test
    void apiAssertionUsesLastSegmentOnly() {
        ExpectDeriver.Derived derived = deriveFull();
        if (derived.expect().hasNonNull("requiredApis")) {
            String apis = derived.expect().get("requiredApis").toString();
            assertThat(apis).doesNotContain("/api/newEnergyShaanxi/");
        }
        assertThat(ExpectDeriver.lastSegment("/a/b/c/detail?x=1")).isEqualTo("detail");
        assertThat(ExpectDeriver.lastSegment("/a/b/")).isEqualTo("b");
        assertThat(ExpectDeriver.lastSegment("plain")).isEqualTo("plain");
    }

    /** 每条断言的 note 都必须在：没有"为什么"，半年后没人知道这题是拍的还是有依据的 */
    @Test
    void everyExpectKeyHasANote() {
        ExpectDeriver.Derived derived = deriveFull();
        var keys = derived.expect().fieldNames();
        while (keys.hasNext()) {
            String key = keys.next();
            assertThat(derived.notes().has(key))
                    .as("expect 键 %s 缺少 note", key)
                    .isTrue();
        }
    }

    /** 派生签名要稳定：同一份 expect 两次签名一致（候选去重依赖它） */
    @Test
    void signatureIsStable() {
        ObjectNode first = deriveFull().expect();
        ObjectNode second = deriveFull().expect();
        assertThat(ExpectDeriver.signature(first)).isEqualTo(ExpectDeriver.signature(second));
        assertThat(ExpectDeriver.signature(first)).contains("forbiddenTypes");
    }

    /** finalFacts 为空时不能崩，要给出 gaps 说明 */
    @Test
    void nullFactsYieldsEmptyButExplained() {
        ExpectDeriver.Derived derived = ExpectDeriver.derive(null, null);
        assertThat(derived.expect().isEmpty()).isTrue();
        assertThat(derived.gaps()).isNotEmpty();
    }

    // ---------------------------------------------------------------- 人做过的减法

    /**
     * ★ 人删掉指标卡 → 必须派生 maxDataCards。
     * <p>
     * 这是实测踩到的：AI 初稿 21 个元素、人删掉 1 个指标卡，原实现什么上限都不派生 ——
     * 「人做过减法」是比「人有这个」更强的信号，却被浪费掉，题只能测「至少有几个」。
     */
    @Test
    void removedDataCardsBecomeMaxDataCards() {
        String ai = """
                {"elementsMap": {
                  "root": {"id": "root", "type": "PageContainer"},
                  "c1": {"id": "c1", "type": "DataCard"},
                  "c2": {"id": "c2", "type": "DataCard"},
                  "c3": {"id": "c3", "type": "DataCard"}
                }}
                """;
        String fin = """
                {"elementsMap": {
                  "root": {"id": "root", "type": "PageContainer"},
                  "c1": {"id": "c1", "type": "DataCard"},
                  "c2": {"id": "c2", "type": "DataCard"}
                }}
                """;
        ExpectDeriver.Derived derived = ExpectDeriver.derive(
                facts(fin), SchemaDiff.of(facts(ai), facts(fin)));

        assertThat(derived.expect().hasNonNull("maxDataCards")).isTrue();
        assertThat(derived.expect().get("maxDataCards").asInt()).isEqualTo(2);
        assertThat(derived.needsConfirm()).contains("maxDataCards");
        assertThat(derived.notes().get("maxDataCards").asText()).contains("删掉了");
    }

    /** 人删掉表格列 → 派生 maxTableColumns（同 maxDataCards 的原则） */
    @Test
    void removedColumnsBecomeMaxTableColumns() {
        String ai = """
                {"elementsMap": {
                  "t": {"id": "t", "type": "TablePro", "config": {"props": {"columns": [
                        {"field": "a"}, {"field": "b"}, {"field": "c"}, {"field": "d"}]}}}
                }}
                """;
        String fin = """
                {"elementsMap": {
                  "t": {"id": "t", "type": "TablePro", "config": {"props": {"columns": [
                        {"field": "a"}, {"field": "b"}]}}}
                }}
                """;
        ExpectDeriver.Derived derived = ExpectDeriver.derive(
                facts(fin), SchemaDiff.of(facts(ai), facts(fin)));

        assertThat(derived.expect().hasNonNull("maxTableColumns")).isTrue();
        assertThat(derived.expect().get("maxTableColumns").asInt()).isEqualTo(2);
        assertThat(derived.needsConfirm()).contains("maxTableColumns");
    }

    /** 人没做过减法时不能凭空给上限 —— 样本恰好 2 个不代表只许 2 个 */
    @Test
    void noMaxWhenNothingWasRemoved() {
        String schema = """
                {"elementsMap": {
                  "root": {"id": "root", "type": "PageContainer"},
                  "c1": {"id": "c1", "type": "DataCard"},
                  "c2": {"id": "c2", "type": "DataCard"}
                }}
                """;
        ExpectDeriver.Derived derived = ExpectDeriver.derive(
                facts(schema), SchemaDiff.of(facts(schema), facts(schema)));

        assertThat(derived.expect().has("maxDataCards")).isFalse();
        assertThat(derived.expect().has("maxTableColumns")).isFalse();
    }
}