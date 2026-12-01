package com.free.ai.semantic;

import com.free.ai.model.document.AiQualityItem;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 冲突检测：找出「两条同时生效、但互相矛盾」的项。
 * <p>
 * 注入是按条累加的，两条相反的项同时进 prompt，模型会二选一（不可预测），
 * 而页面上两条都显示"生效中"。这类矛盾在人工写规则时必然出现
 * （"用 Tabs 分页" vs "不要用 Tabs"），自动挖出来的也会（同属性一条说 array 一条说 object）。
 * <p>
 * <b>只报告、不阻止</b>：自然语言的"相反"没有可靠算法，误报一定存在。
 */
class ItemConflictDetectorTest {

    private AiQualityItem item(String id, String text, String component, String propPath) {
        AiQualityItem item = new AiQualityItem();
        item.setId(id);
        item.setText(text);
        item.setComponent(component);
        item.setPropPath(propPath);
        item.setType(AiQualityItem.TYPE_RULE);
        return item;
    }

    @Test
    void singleItemHasNoConflict() {
        assertThat(ItemConflictDetector.detect(List.of(item("a", "只能有一个图表网格。", null, null))))
                .isEmpty();
        assertThat(ItemConflictDetector.detect(null)).isEmpty();
        assertThat(ItemConflictDetector.detect(List.of())).isEmpty();
    }

    /** 同一组件同一属性、正文不同 → 结构性冲突（这条判定是确定的，不靠相似度） */
    @Test
    void sameComponentSamePropWithDifferentTextConflicts() {
        List<ItemConflictDetector.Conflict> conflicts = ItemConflictDetector.detect(List.of(
                item("a", "ChartPro 的 grids 必须是 array。", "ChartPro", "config.props.grids"),
                item("b", "ChartPro 的 grids 必须是 object。", "ChartPro", "config.props.grids")));

        assertThat(conflicts).hasSize(1);
        assertThat(conflicts.get(0).aId()).isEqualTo("a");
        assertThat(conflicts.get(0).bId()).isEqualTo("b");
        assertThat(conflicts.get(0).reason()).contains("ChartPro");
    }

    /** 同一属性、正文完全一样 → 不算冲突（那只是重复，网关会去重） */
    @Test
    void identicalTextIsNotAConflict() {
        List<ItemConflictDetector.Conflict> conflicts = ItemConflictDetector.detect(List.of(
                item("a", "ChartPro 的 grids 必须是 array。", "ChartPro", "config.props.grids"),
                item("b", "ChartPro 的 grids 必须是 array。", "ChartPro", "config.props.grids")));
        assertThat(conflicts).isEmpty();
    }

    /** 不同组件同属性不算冲突：两个组件可以有各自的约束 */
    @Test
    void differentComponentsDoNotConflict() {
        List<ItemConflictDetector.Conflict> conflicts = ItemConflictDetector.detect(List.of(
                item("a", "ChartPro 的 grids 必须是 array。", "ChartPro", "config.props.grids"),
                item("b", "TablePro 的 grids 必须是 object。", "TablePro", "config.props.grids")));
        assertThat(conflicts).isEmpty();
    }

    /**
     * 表述接近但内容不一致 → 提示人工确认。
     * <p>
     * 这里**不做极性判断**：实测"相反"没有可靠算法（中文里"不要用 Tabs"和
     * "用 Tabs"的字符二元组 Jaccard 相似度会超过 0.45，几乎所有中文句子都超），
     * 猜错比不猜更糟 —— 人会学会忽略这个提示。所以只说"值得看一眼"。
     */
    @Test
    void similarButDifferentTextSuggestsManualReview() {
        List<ItemConflictDetector.Conflict> conflicts = ItemConflictDetector.detect(List.of(
                item("a", "多个图表请用 Tabs 分页承载，不要堆在一个网格里。", null, null),
                item("b", "多个图表请用 Tabs 分页承载，不要分散到多个网格里。", null, null)));

        assertThat(conflicts).hasSize(1);
        assertThat(conflicts.get(0).reason()).contains("人工确认");
    }

    /** 完全无关的两条不该被报成冲突：噪音多了，人会直接关掉这个功能 */
    @Test
    void unrelatedItemsAreNotReported() {
        List<ItemConflictDetector.Conflict> conflicts = ItemConflictDetector.detect(List.of(
                item("a", "ChartPro 的 grids 必须是 array。", null, null),
                item("b", "表格列要覆盖明细字段，不要只用一列。", null, null)));
        assertThat(conflicts).isEmpty();
    }
}
