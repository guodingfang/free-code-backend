package com.free.ai.semantic;

import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenLesson;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 注入网关。
 * <p>
 * 最要紧的两条验收都在这里：
 * <ol>
 *   <li><b>0 条规则时 block 为 null</b> —— 保证"没有规则"与"今天"逐字节一致；</li>
 *   <li><b>变体说过的内容不再重复注入</b> —— 重复会让模型以为那是两条独立要求。</li>
 * </ol>
 */
class AssetGatewayTest {

    private final LessonSelector selector = mock(LessonSelector.class);
    private final AiProperties properties = new AiProperties();

    private AssetGateway gateway() {
        return new AssetGateway(selector, properties);
    }

    private AiGenLesson lesson(String id, String text) {
        AiGenLesson lesson = new AiGenLesson();
        lesson.setId(id);
        lesson.setText(text);
        lesson.setKind(AiGenLesson.KIND_PROP_TYPE);
        lesson.setTier(AiGenLesson.TIER_MECHANICAL);
        lesson.setStatus(AiGenLesson.STATUS_ACTIVE);
        return lesson;
    }

    private void given(AiGenLesson... lessons) {
        when(selector.select(anyString(), anyString(), any(), any(), anyInt()))
                .thenReturn(List.of(lessons));
    }

    @Test
    void emptyWhenNoLessons() {
        given();
        AssetGateway.Bundle bundle = gateway().assemble(
                AiGenLesson.LAYER_ACT, "page_generate", "做一个页面", null, List.of());
        assertThat(bundle.isEmpty()).isTrue();
        assertThat(bundle.block()).isNull();
        assertThat(bundle.lessonIds()).isEmpty();
    }

    @Test
    void emptyWhenSwitchOff() {
        given(lesson("l1", "ChartPro 的 grids 必须是 array。"));
        properties.getLessons().setEnabled(false);
        assertThat(gateway().assemble(AiGenLesson.LAYER_ACT, "page_generate", "x", null, List.of())
                .isEmpty()).isTrue();
    }

    @Test
    void rendersHeaderAndBullets() {
        given(lesson("l1", "ChartPro 的 grids 必须是 array。"),
                lesson("l2", "TablePro 没有 showPagination 这个属性。"));
        AssetGateway.Bundle bundle = gateway().assemble(
                AiGenLesson.LAYER_ACT, "page_generate", "做一个页面", null, List.of());

        assertThat(bundle.block()).startsWith("[本平台已知缺陷");
        assertThat(bundle.block()).contains("- ChartPro 的 grids 必须是 array。");
        assertThat(bundle.block()).contains("- TablePro 没有 showPagination 这个属性。");
        assertThat(bundle.lessonIds()).containsExactly("l1", "l2");
        assertThat(bundle.chars()).isGreaterThan(0);
    }

    /** 变体已经说过的话不再注入：两边都拼一遍会让模型以为这是两条要求 */
    @Test
    void skipsLessonsAlreadyCoveredByVariants() {
        given(lesson("l1", "页面只保留一个图表网格"));
        AssetGateway.Bundle bundle = gateway().assemble(
                AiGenLesson.LAYER_ACT, "page_generate", "做一个页面", null,
                List.of("页面只保留一个图表网格，多个图表用 Tabs 承载。"));
        assertThat(bundle.isEmpty()).isTrue();
    }

    /** 预算：超长的那条整条丢弃，不截半句 —— 半句规则会被当成完整要求执行 */
    @Test
    void dropsLinesThatWouldExceedBudget() {
        properties.getLessons().setMaxInjectChars(60);
        String longText = "这是一条非常长的规则".repeat(6) + "。";
        given(lesson("l1", longText), lesson("l2", "短规则必须遵守。"));
        AssetGateway.Bundle bundle = gateway().assemble(
                AiGenLesson.LAYER_ACT, "page_generate", "x", null, List.of());

        assertThat(bundle.block()).doesNotContain(longText);
        assertThat(bundle.lessonIds()).containsExactly("l2");
    }

    /** reason 层用更小的预算：决策只输出 256 token，不能被规则挤占 */
    @Test
    void reasonLayerUsesSmallerBudget() {
        properties.getLessons().setMaxReasonChars(20);
        given(lesson("l1", "新建页面必须先 confirm_plan 再 generate_page，否则返回 1200。"));
        AssetGateway.Bundle bundle = gateway().assemble(
                AiGenLesson.LAYER_REASON, "agent", "做个页面", null, List.of());
        assertThat(bundle.isEmpty()).isTrue();
    }

    @Test
    void newlinesAreFlattenedToOneLine() {
        given(lesson("l1", "第一行\n第二行必须合并成一行。"));
        AssetGateway.Bundle bundle = gateway().assemble(
                AiGenLesson.LAYER_ACT, "page_generate", "x", null, List.of());
        assertThat(bundle.block()).contains("- 第一行 第二行必须合并成一行。");
        assertThat(bundle.block().lines().filter(line -> line.startsWith("- ")).count()).isEqualTo(1);
    }

    /** 选择器抛异常时不能阻塞生成：注入是增强，不是主链路 */
    @Test
    void selectorFailureDegradesToEmpty() {
        when(selector.select(anyString(), anyString(), any(), any(), anyInt()))
                .thenThrow(new IllegalStateException("boom"));
        assertThat(gateway().assemble(AiGenLesson.LAYER_ACT, "page_generate", "x", null, List.of())
                .isEmpty()).isTrue();
    }

    @Test
    void hashChangesWhenContentChanges() {
        given(lesson("l1", "规则内容甲的正文。"));
        String first = gateway().assemble(AiGenLesson.LAYER_ACT, "page_generate", "x", null, List.of())
                .hash();

        AssetGateway other = gateway();
        given(lesson("l1", "规则内容乙的正文。"));
        String second = other.assemble(AiGenLesson.LAYER_ACT, "page_generate", "x", null, List.of())
                .hash();

        assertThat(first).isNotEqualTo(second);
    }
}
