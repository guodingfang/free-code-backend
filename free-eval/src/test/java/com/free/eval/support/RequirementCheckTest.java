package com.free.eval.support;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 「需求符合率」的口径边界。
 * <p>
 * 这里的关键不是"哪些算"，而是**哪些不算**：运行时事实与渲染烟测必须排除。
 * 混进来的后果是——一个结构完全合法、只是没按需求做的页面，会被算成"需求也做对了"，
 * 那就又变回"usableRate 换个名字"，等于什么都没解决。
 */
class RequirementCheckTest {

    @Test
    void countsExpectDerivedChecks() {
        assertThat(EvalJudge.isRequirementCheck("type:TablePro")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("anyType:ChartPro|ColumnChart")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("forbidden:DataCard")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("child:Tabs>TabPanelPage")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("series:bar")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("forbiddenSeries:column")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("style:padding")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("api:/neMediumLongPositionOverview/sum")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("field:allElectricityCharge")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("var:overviewData")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("ds:trading_unit_list")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("dict:trade_cycle")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("minDataCards")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("maxTableColumns")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("minSelectOptions")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("maxChartGrids")).isTrue();
        assertThat(EvalJudge.isRequirementCheck("forbidInventedApis")).isTrue();
    }

    /** 运行时事实：它们回答"能不能用"，不是"对不对"，混进需求符合率就等于没度量 */
    @Test
    void excludesRuntimeFacts() {
        assertThat(EvalJudge.isRequirementCheck("parseOk")).isFalse();
        assertThat(EvalJudge.isRequirementCheck("schema")).isFalse();
        assertThat(EvalJudge.isRequirementCheck("validated")).isFalse();
        assertThat(EvalJudge.isRequirementCheck("errors")).isFalse();
        assertThat(EvalJudge.isRequirementCheck("warnings")).isFalse();
        assertThat(EvalJudge.isRequirementCheck("truncated")).isFalse();
        assertThat(EvalJudge.isRequirementCheck("sse")).isFalse();
    }

    /** 无条件绑定检查与渲染烟测也不进：它们对所有用例都成立，放进来只会稀释分母 */
    @Test
    void excludesUnconditionalBindingsAndRenderSmoke() {
        assertThat(EvalJudge.isRequirementCheck("hasDataSource")).isFalse();
        assertThat(EvalJudge.isRequirementCheck("dataBinding")).isFalse();
        assertThat(EvalJudge.isRequirementCheck("applySmoke")).isFalse();
        assertThat(EvalJudge.isRequirementCheck("applySmoke:skipped")).isFalse();
    }

    @Test
    void toleratesNullOrBlank() {
        assertThat(EvalJudge.isRequirementCheck(null)).isFalse();
        assertThat(EvalJudge.isRequirementCheck("")).isFalse();
        assertThat(EvalJudge.isRequirementCheck("   ")).isFalse();
    }
}
