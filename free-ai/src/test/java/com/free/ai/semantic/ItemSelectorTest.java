package com.free.ai.semantic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.repository.AiQualityItemRepository;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 项选择：注入什么、不注入什么。
 * <p>
 * 最要紧的一条是「不该注入时必须一条都不注入」。项会被拼进每一次生成，
 * 多注入一条无关项不是"多一点约束"，而是把真正相关的那条稀释掉 ——
 * 而这件事在指标上完全看不出来。
 */
class ItemSelectorTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final AiQualityItemRepository repository = mock(AiQualityItemRepository.class);
    private final AiProperties properties = new AiProperties();

    private ItemSelector selector() {
        return new ItemSelector(repository, properties);
    }

    private AiQualityItem item(String id, String text, List<String> layers, List<String> appliesTo) {
        AiQualityItem item = new AiQualityItem();
        item.setId(id);
        item.setText(text);
        item.setType(AiQualityItem.TYPE_RULE);
        item.setStatus(AiQualityItem.STATUS_ACTIVE);
        item.setSource(AiQualityItem.SOURCE_AUTO_METRIC);
        item.setLayers(layers);
        item.setAppliesTo(appliesTo);
        item.setInjectionCount(0);
        return item;
    }

    private void given(AiQualityItem... items) {
        when(repository.findByStatusOrderByCreatedAtDesc(AiQualityItem.STATUS_ACTIVE))
                .thenReturn(List.of(items));
    }

    @Test
    void disabledSwitchYieldsNothing() {
        given(item("1", "ChartPro 的 grids 必须是 array。",
                List.of(AiQualityItem.LAYER_ACT), List.of("page_generate")));
        properties.getLessons().setEnabled(false);
        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_generate", "做一个图表页",
                null, 5)).isEmpty();
    }

    /** 层闸门：{@code layers} 不含当前层就不注入 */
    @Test
    void layerGateBlocksItemsNotTargetingThatLayer() {
        given(item("1", "ChartPro 的 grids 必须是 array。",
                List.of(AiQualityItem.LAYER_ACT), List.of("page_generate")));

        assertThat(selector().select(AiQualityItem.LAYER_PLAN, "page_generate", "x", null, 5))
                .isEmpty();
        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_generate", "x", null, 5))
                .hasSize(1);
    }

    /**
     * 老数据没有 {@code layers} 时只进 act。
     * <p>
     * 最保守的选择：进 plan 会改变规划，进 reason 会挤占 256 token 的决策预算。
     */
    @Test
    void missingLayersDefaultsToActOnly() {
        AiQualityItem legacy = item("1", "某条约束必须遵守。", null, List.of("page_generate"));
        given(legacy);

        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_generate", "x", null, 5))
                .hasSize(1);
        assertThat(selector().select(AiQualityItem.LAYER_PLAN, "page_generate", "x", null, 5))
                .isEmpty();
    }

    @Test
    void sceneMustBeWhitelisted() {
        given(item("1", "ChartPro 的 grids 必须是 array。",
                List.of(AiQualityItem.LAYER_ACT), List.of("page_generate")));

        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_modify", "改标题", null, 5))
                .isEmpty();
        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_generate", "做一个图表页",
                null, 5)).hasSize(1);
    }

    /** reason 层只认 agent：把页面生成规则漏进决策消息会挤占 256 token 的输出预算 */
    @Test
    void reasonLayerOnlyTakesAgentScopedItems() {
        given(item("1", "新建页面必须先 confirm_plan。",
                        List.of(AiQualityItem.LAYER_REASON), List.of("agent")),
                item("2", "ChartPro 的 grids 必须是 array。",
                        List.of(AiQualityItem.LAYER_ACT), List.of("page_generate")));

        assertThat(selector().select(AiQualityItem.LAYER_REASON, "agent", "做个页面", null, 5))
                .extracting(AiQualityItem::getId)
                .containsExactly("1");
    }

    @Test
    void keywordGateBlocksUnrelatedItems() {
        AiQualityItem paging = item("1", "分页参数写在 Pagination 子元素上。",
                List.of(AiQualityItem.LAYER_ACT), List.of("page_generate"));
        paging.setWhenKeywords(List.of("分页", "翻页"));
        given(paging);

        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_generate",
                "做一个营收指标卡", null, 5)).isEmpty();
        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_generate",
                "做一个带分页的明细表", null, 5)).hasSize(1);
    }

    /** 组件闸门：页面里没有这个组件，就不该注入针对它的项 */
    @Test
    void componentGateSkipsWhenComponentAbsent() throws Exception {
        AiQualityItem chart = item("1", "ChartPro 的 grids 必须是 array。",
                List.of(AiQualityItem.LAYER_ACT), List.of("page_modify"));
        chart.setComponent("ChartPro");
        given(chart);

        var tableOnly = mapper.readTree("{\"elementsMap\":{\"t\":{\"type\":\"TablePro\"}}}");
        var withChart = mapper.readTree("{\"elementsMap\":{\"c\":{\"type\":\"ChartPro\"}}}");

        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_modify", "改一下", tableOnly, 5))
                .isEmpty();
        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_modify", "改一下", withChart, 5))
                .hasSize(1);
    }

    /** 空页面不做组件闸门：从零生成时类型集合必然为空，加了闸门就永远不注入 */
    @Test
    void emptySchemaDoesNotBlockByComponent() {
        AiQualityItem chart = item("1", "ChartPro 的 grids 必须是 array。",
                List.of(AiQualityItem.LAYER_ACT), List.of("page_generate"));
        chart.setComponent("ChartPro");
        given(chart);
        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_generate", "做个图表页",
                null, 5)).hasSize(1);
    }

    @Test
    void dedupesIdenticalText() {
        given(item("1", "ChartPro 的 grids 必须是 array。",
                        List.of(AiQualityItem.LAYER_ACT), List.of("page_generate")),
                item("2", "ChartPro 的 grids 必须是 array。",
                        List.of(AiQualityItem.LAYER_ACT), List.of("page_generate")));
        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_generate", "x", null, 5))
                .hasSize(1);
    }

    @Test
    void respectsMax() {
        given(item("1", "a 规则必须遵守第一条。", List.of(AiQualityItem.LAYER_ACT), List.of("page_generate")),
                item("2", "b 规则必须遵守第二条。", List.of(AiQualityItem.LAYER_ACT), List.of("page_generate")),
                item("3", "c 规则必须遵守第三条。", List.of(AiQualityItem.LAYER_ACT), List.of("page_generate")));
        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_generate", "x", null, 2))
                .hasSize(2);
    }

    /**
     * 排序：已证明有效的优先，其次机械可判定，最后才是注入次数少的。
     * <p>
     * 没有第一条，好项会被源源不断的新项挤出预算，而"被挤出"在指标上完全看不出来。
     */
    @Test
    void prefersEffectiveThenMechanicalThenLeastInjected() {
        AiQualityItem many = item("1", "老的新规则必须遵守内容一。",
                List.of(AiQualityItem.LAYER_ACT), List.of("page_generate"));
        many.setInjectionCount(500);
        AiQualityItem few = item("2", "另一条新规则必须遵守内容二。",
                List.of(AiQualityItem.LAYER_ACT), List.of("page_generate"));
        few.setInjectionCount(1);
        AiQualityItem proven = item("3", "已验证有效的规则内容三。",
                List.of(AiQualityItem.LAYER_ACT), List.of("page_generate"));
        proven.setInjectionCount(999);
        proven.setVerdict(AiQualityItem.VERDICT_EFFECTIVE);
        given(many, few, proven);

        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_generate", "x", null, 5))
                .extracting(AiQualityItem::getId)
                .containsExactly("3", "2", "1");
    }

    /**
     * 槽位有限时，命中了关键词的规则优先于没命中关键词的通用规则。
     * <p>
     * 老口径只按注入次数轮转：通用规则（如“表格空单元格默认留空”）会占掉槽位，
     * 而“分页参数取 $event.currentPage”这种与本题直接相关的规则进不来，
     * 页面上看起来"记忆开启了"，实际注入的却是无关约束。
     */
    @Test
    void prefersKeywordMatchedItemOverGenericWhenCapped() {
        AiQualityItem generic = item("1", "通用规则必须遵守内容一。",
                List.of(AiQualityItem.LAYER_ACT), List.of("page_generate"));
        AiQualityItem paging = item("2", "分页规则必须遵守内容二。",
                List.of(AiQualityItem.LAYER_ACT), List.of("page_generate"));
        paging.setWhenKeywords(List.of("分页", "页码"));
        given(generic, paging);

        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_generate",
                "表格需要分页", null, 1))
                .extracting(AiQualityItem::getId)
                .containsExactly("2");
    }

    /** 页面里真实出现了该组件时，组件专属规则比通用规则更相关 */
    @Test
    void prefersComponentPresentItemOverGenericWhenCapped() throws Exception {
        AiQualityItem generic = item("1", "通用规则必须遵守内容一。",
                List.of(AiQualityItem.LAYER_ACT), List.of("page_modify"));
        AiQualityItem chart = item("2", "ChartPro 规则必须遵守内容二。",
                List.of(AiQualityItem.LAYER_ACT), List.of("page_modify"));
        chart.setComponent("ChartPro");
        given(generic, chart);
        var withChart = mapper.readTree("{\"elementsMap\":{\"c\":{\"type\":\"ChartPro\"}}}");

        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_modify",
                "改一下", withChart, 1))
                .extracting(AiQualityItem::getId)
                .containsExactly("2");
    }

    /** 生效但正文为空的项不能注入：没有正文就没有任何东西能进 prompt */
    @Test
    void skipsItemsWithoutText() {
        AiQualityItem empty = item("1", "   ", List.of(AiQualityItem.LAYER_ACT), List.of("page_generate"));
        given(empty);
        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_generate", "x", null, 5))
                .isEmpty();
    }

    /** 读库失败必须降级为"不注入"，不能让生成失败 */
    @Test
    void repositoryFailureDegradesToEmpty() {
        when(repository.findByStatusOrderByCreatedAtDesc(AiQualityItem.STATUS_ACTIVE))
                .thenThrow(new IllegalStateException("mongo down"));
        assertThat(selector().select(AiQualityItem.LAYER_ACT, "page_generate", "x", null, 5))
                .isEmpty();
    }

    @Test
    void componentTypesReadsBothElementsAndMap() throws Exception {
        var schema = mapper.readTree("""
                {
                  "elementsMap": {"a": {"type": "DataCard"}},
                  "elements": [{"id": "r", "type": "PageContainer", "elements": [
                    {"id": "b", "type": "TablePro"}
                  ]}]
                }
                """);
        assertThat(ItemSelector.componentTypes(schema))
                .containsExactlyInAnyOrder("DataCard", "PageContainer", "TablePro");
    }

    /** 变更后必须能主动失效，否则"激活了但不生效"会让人以为是 bug */
    @Test
    void invalidateClearsCache() {
        given(item("1", "规则内容必须遵守。", List.of(AiQualityItem.LAYER_ACT), List.of("page_generate")));
        ItemSelector selector = selector();
        assertThat(selector.select(AiQualityItem.LAYER_ACT, "page_generate", "x", null, 5)).hasSize(1);

        given();
        // 未失效时仍读缓存
        assertThat(selector.select(AiQualityItem.LAYER_ACT, "page_generate", "x", null, 5)).hasSize(1);
        selector.invalidate();
        assertThat(selector.select(AiQualityItem.LAYER_ACT, "page_generate", "x", null, 5)).isEmpty();
    }
}
