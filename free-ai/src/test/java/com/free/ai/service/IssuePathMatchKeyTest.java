package com.free.ai.service;

import com.free.ai.service.impl.EvalGrowthServiceImpl;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 「这条高频问题是否已有规则覆盖」的匹配规则。
 * <p>
 * <b>为什么必须锁住它</b>：前端在每条高频问题旁放了「汇入自成长」按钮。
 * 如果覆盖判断错了，会出两种事：
 * <ul>
 *   <li>漏判（明明有规则却说没有）→ 人点了按钮什么都没新增，以为功能坏了。
 *       这正是实测遇到的：{@code UNKNOWN_PROP … legendPosition} 与自成长里
 *       「ChartPro 没有 legendPosition 这个属性」是同一条，且已 active；</li>
 *   <li>误判（明明没有规则却说有）→ 人不再去汇入，真正该沉淀的规则永远进不来。</li>
 * </ul>
 * 两种都比"没有这个按钮"更糟，所以匹配规则必须是确定的、可被单测穷举的。
 */
class IssuePathMatchKeyTest {

    /**
     * ★ 展示路径与规则项 dedupKey 必须能对上。
     * <p>
     * 展示路径带元素 id（{@code el_chart_qty}，每次生成都变），
     * 规则项用组件类型（{@code ChartPro}）—— 所以只能按「错误码 + 属性路径」匹配。
     */
    @Test
    void elementIdIsStrippedSoPathsMatchAcrossGenerations() {
        assertThat(EvalGrowthServiceImpl.matchKeyOf(
                "UNKNOWN_PROP /elementsMap/el_chart_qty/config/props/legendPosition"))
                .isEqualTo("UNKNOWN_PROP|config.props.legendPosition");
        // 同一条属性、不同元素 id、不同类型 → 同一个匹配键（这才叫"同一类问题"）
        assertThat(EvalGrowthServiceImpl.matchKeyOf(
                "UNKNOWN_PROP /elementsMap/CardPro_awp5jovjbs/config/props/legendPosition"))
                .isEqualTo("UNKNOWN_PROP|config.props.legendPosition");
    }

    /** 规则项的 dedupKey 后缀要与上面的结果同构，否则永远匹配不上 */
    @Test
    void matchesItemDedupKeySuffix() {
        String dedupKey = "item:metric:UNKNOWN_PROP|ChartPro|config.props.legendPosition";
        String suffix = dedupKey.substring("item:metric:".length());
        String[] parts = suffix.split("\\|", 3);
        String matchKey = parts[0] + "|" + parts[2];

        assertThat(matchKey).isEqualTo(EvalGrowthServiceImpl.matchKeyOf(
                "UNKNOWN_PROP /elementsMap/el_chart_qty/config/props/legendPosition"));
    }

    /** /elements/<index>/ 前缀同样要剥掉 */
    @Test
    void stripsElementsIndexPrefix() {
        assertThat(EvalGrowthServiceImpl.matchKeyOf(
                "PROP_TYPE /elements/3/config/props/grids"))
                .isEqualTo("PROP_TYPE|config.props.grids");
    }

    /**
     * 保留 {@code config.props} 前缀，不能只留属性名。
     * <p>
     * {@code props.grids} 与 {@code config.props.grids} 语义不同，合并会造出错误规则。
     */
    @Test
    void keepsConfigPropsPrefix() {
        assertThat(EvalGrowthServiceImpl.matchKeyOf("PROP_TYPE /elementsMap/a/props/grids"))
                .isEqualTo("PROP_TYPE|props.grids");
        assertThat(EvalGrowthServiceImpl.matchKeyOf("PROP_TYPE /elementsMap/a/config/props/grids"))
                .isEqualTo("PROP_TYPE|config.props.grids");
    }

    /** 问题落在元素本身（无属性路径）时用 "-"，不能返回 null —— 那也是可覆盖的 */
    @Test
    void elementLevelIssueUsesDash() {
        assertThat(EvalGrowthServiceImpl.matchKeyOf("PROP_TYPE /elementsMap/el_1"))
                .isEqualTo("PROP_TYPE|-");
    }

    /** 格式不对时返回 null（宁可判"未覆盖"，也不要抛错让整页挂掉） */
    @Test
    void malformedPathYieldsNull() {
        assertThat(EvalGrowthServiceImpl.matchKeyOf(null)).isNull();
        assertThat(EvalGrowthServiceImpl.matchKeyOf("")).isNull();
        assertThat(EvalGrowthServiceImpl.matchKeyOf("NO_SPACE_HERE")).isNull();
    }
}
