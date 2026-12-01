package com.free.ai.semantic;

import com.free.ai.client.knowledge.ExemplarClient;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.service.ItemInjectionCounter;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 注入网关：三源合成一段文本。
 * <p>
 * 三条最要紧的验收都在这里：
 * <ol>
 *   <li><b>0 条内容时 block 为 null</b> —— 保证"什么都没配"与"今天"逐字节一致；</li>
 *   <li><b>分层投递</b> —— 变体不进 reason（会把 256 token 的决策输出挤掉），
 *       范例只在 act（规划阶段还没有元素）；</li>
 *   <li><b>段内配额生效</b> —— 变体是人的整段创作，不限制会把规则和范例全挤掉，
 *       而"变体吃光预算"这件事在指标上完全看不出来。</li>
 * </ol>
 */
class AssetGatewayTest {

    private final ItemSelector itemSelector = mock(ItemSelector.class);
    private final ExemplarClient exemplarClient = mock(ExemplarClient.class);
    private final ItemInjectionCounter injectionCounter = mock(ItemInjectionCounter.class);
    private final AiProperties properties = new AiProperties();

    private AssetGateway gateway() {
        return new AssetGateway(itemSelector, exemplarClient, injectionCounter, properties);
    }

    private AiQualityItem rule(String id, String text) {
        AiQualityItem item = new AiQualityItem();
        item.setId(id);
        item.setText(text);
        item.setType(AiQualityItem.TYPE_RULE);
        item.setStatus(AiQualityItem.STATUS_ACTIVE);
        item.setSource(AiQualityItem.SOURCE_AUTO_METRIC);
        return item;
    }

    private AiQualityItem variant(String id, String text) {
        AiQualityItem item = new AiQualityItem();
        item.setId(id);
        item.setText(text);
        item.setType(AiQualityItem.TYPE_VARIANT);
        item.setStatus(AiQualityItem.STATUS_ACTIVE);
        item.setSource(AiQualityItem.SOURCE_MANUAL);
        return item;
    }

    private void given(AiQualityItem... items) {
        when(itemSelector.select(anyString(), anyString(), any(), any(), anyInt()))
                .thenReturn(List.of(items));
        when(exemplarClient.outlines(any(), any(), anyInt())).thenReturn(List.of());
    }

    @Test
    void emptyWhenNothingConfigured() {
        given();
        AssetGateway.Bundle bundle = gateway().assemble(
                AiQualityItem.LAYER_ACT, "page_generate", "做一个页面", null, null);
        assertThat(bundle.isEmpty()).isTrue();
        assertThat(bundle.block()).isNull();
        assertThat(bundle.itemIds()).isEmpty();
        assertThat(bundle.variantIds()).isEmpty();
        // 一条都没注入时不该记计数，否则效果回写的分母会被无中生有地撑大
        verify(injectionCounter, never()).record(any());
    }

    @Test
    void emptyWhenSwitchOff() {
        given(rule("l1", "ChartPro 的 grids 必须是 array。"));
        properties.getLessons().setEnabled(false);
        assertThat(gateway().assemble(AiQualityItem.LAYER_ACT, "page_generate", "x", null, null)
                .isEmpty()).isTrue();
    }

    @Test
    void rendersRulesWithHeader() {
        given(rule("l1", "ChartPro 的 grids 必须是 array。"),
                rule("l2", "TablePro 没有 showPagination 这个属性。"));
        AssetGateway.Bundle bundle = gateway().assemble(
                AiQualityItem.LAYER_ACT, "page_generate", "做一个页面", null, null);

        assertThat(bundle.block()).startsWith("[本平台已知缺陷");
        assertThat(bundle.block()).contains("- ChartPro 的 grids 必须是 array。");
        assertThat(bundle.itemIds()).containsExactly("l1", "l2");
        assertThat(bundle.variantIds()).isEmpty();
        assertThat(bundle.chars()).isGreaterThan(0);
        // 真进了 prompt 的才计数
        verify(injectionCounter).record(List.of("l1", "l2"));
    }

    /** 变体进 act 与 plan，但**不进 reason**：决策只输出 256 token */
    @Test
    void variantsGoToActAndPlanButNotReason() {
        given(variant("v-1", "页面只保留一个图表网格，多个图表用 Tabs 承载。"));

        AssetGateway.Bundle act = gateway().assemble(
                AiQualityItem.LAYER_ACT, "page_generate", "x", null, null);
        assertThat(act.block()).startsWith("[额外要求]");
        assertThat(act.variantIds()).containsExactly("v-1");

        AssetGateway.Bundle plan = gateway().assemble(
                AiQualityItem.LAYER_PLAN, "page_plan", "x", null, null);
        assertThat(plan.variantIds()).containsExactly("v-1");

        AssetGateway.Bundle reason = gateway().assemble(
                AiQualityItem.LAYER_REASON, "agent", "x", null, null);
        assertThat(reason.isEmpty()).isTrue();
        assertThat(reason.variantIds()).isEmpty();
    }

    /** 两个来源都要在时：变体在前、规则在后，各带各的标题 */
    @Test
    void variantSectionComesBeforeRuleSection() {
        given(variant("v-1", "页面只保留一个图表网格。"),
                rule("l1", "ChartPro 的 grids 必须是 array。"));
        AssetGateway.Bundle bundle = gateway().assemble(
                AiQualityItem.LAYER_ACT, "page_generate", "x", null, null);

        assertThat(bundle.block()).contains("[额外要求]");
        assertThat(bundle.block()).contains("[本平台已知缺陷");
        assertThat(bundle.block().indexOf("[额外要求]"))
                .isLessThan(bundle.block().indexOf("[本平台已知缺陷"));
        assertThat(bundle.itemIds()).containsExactlyInAnyOrder("v-1", "l1");
        assertThat(bundle.variantIds()).containsExactly("v-1");
    }

    /** 范例只在 act 层，且带 id 才能 markHit、才能算 exemplarHitCount */
    @Test
    void exemplarOnlyOnActLayerAndCarriesId() {
        given();
        when(exemplarClient.outlines(any(), any(), anyInt())).thenReturn(List.of(
                new ExemplarClient.Outline("ex-1",
                        "18 个元素：PageContainer / SearchForm / TablePro")));

        AssetGateway.Bundle act = gateway().assemble(
                AiQualityItem.LAYER_ACT, "page_generate", "做明细页", null, 1L);
        assertThat(act.block()).contains("[同类页面的参考结构]");
        assertThat(act.exemplarIds()).containsExactly("ex-1");

        AssetGateway.Bundle plan = gateway().assemble(
                AiQualityItem.LAYER_PLAN, "page_plan", "做明细页", null, 1L);
        assertThat(plan.isEmpty()).isTrue();
    }

    /** 预算：超长的那条整条丢弃，不截半句 —— 半句规则会被当成完整要求执行 */
    @Test
    void dropsLinesThatWouldExceedBudget() {
        properties.getLessons().setMaxInjectChars(60);
        String longText = "这是一条非常长的规则".repeat(6) + "。";
        given(rule("l1", longText), rule("l2", "短规则必须遵守。"));
        AssetGateway.Bundle bundle = gateway().assemble(
                AiQualityItem.LAYER_ACT, "page_generate", "x", null, null);

        assertThat(bundle.block()).doesNotContain(longText);
        // 被预算丢掉的不记进埋点，否则效果回写会把它算成"注入过"
        assertThat(bundle.itemIds()).containsExactly("l2");
    }

    /** reason 层用更小的预算：决策只输出 256 token，不能被规则挤占 */
    @Test
    void reasonLayerUsesSmallerBudget() {
        properties.getLessons().setMaxReasonChars(20);
        given(rule("l1", "新建页面必须先 confirm_plan 再 generate_page，否则返回 1200。"));
        assertThat(gateway().assemble(AiQualityItem.LAYER_REASON, "agent", "做个页面", null, null)
                .isEmpty()).isTrue();
    }

    @Test
    void newlinesAreFlattenedToOneLine() {
        given(rule("l1", "第一行\n第二行必须合并成一行。"));
        AssetGateway.Bundle bundle = gateway().assemble(
                AiQualityItem.LAYER_ACT, "page_generate", "x", null, null);
        assertThat(bundle.block()).contains("- 第一行 第二行必须合并成一行。");
        assertThat(bundle.block().lines().filter(line -> line.startsWith("- ")).count()).isEqualTo(1);
    }

    /** 选择器抛异常时不能阻塞生成：注入是增强，不是主链路 */
    @Test
    void selectorFailureDegradesToEmpty() {
        when(itemSelector.select(anyString(), anyString(), any(), any(), anyInt()))
                .thenThrow(new IllegalStateException("boom"));
        assertThat(gateway().assemble(AiQualityItem.LAYER_ACT, "page_generate", "x", null, null)
                .isEmpty()).isTrue();
    }

    /** 范例检索失败也要降级：知识域不可用不该让整次生成失败 */
    @Test
    void exemplarFailureDegradesToEmpty() {
        given();
        when(exemplarClient.outlines(any(), any(), anyInt()))
                .thenThrow(new IllegalStateException("knowledge down"));
        assertThat(gateway().assemble(AiQualityItem.LAYER_ACT, "page_generate", "x", null, 1L)
                .isEmpty()).isTrue();
    }

    @Test
    void hashChangesWhenContentChanges() {
        given(rule("l1", "规则内容甲的正文。"));
        String first = gateway().assemble(AiQualityItem.LAYER_ACT, "page_generate", "x", null, null)
                .hash();

        AssetGateway other = gateway();
        given(rule("l1", "规则内容乙的正文。"));
        String second = other.assemble(AiQualityItem.LAYER_ACT, "page_generate", "x", null, null)
                .hash();

        assertThat(first).isNotEqualTo(second);
    }
}
