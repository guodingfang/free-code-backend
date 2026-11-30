package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenLesson;
import com.free.ai.repository.AiGenLessonRepository;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 规则选择：注入什么、不注入什么。
 * <p>
 * 这里最重要的一条是「不该注入时必须一条都不注入」。
 * 规则是会被拼进每一次生成的，多注入一条无关规则不是"多一点约束"，
 * 而是把真正相关的那条稀释掉 —— 而这件事在指标上完全看不出来。
 */
class LessonSelectorTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final AiGenLessonRepository repository = mock(AiGenLessonRepository.class);
    private final AiProperties properties = new AiProperties();

    private LessonSelector selector() {
        return new LessonSelector(repository, properties);
    }

    private AiGenLesson lesson(String id, String text, List<String> appliesTo) {
        AiGenLesson lesson = new AiGenLesson();
        lesson.setId(id);
        lesson.setText(text);
        lesson.setStatus(AiGenLesson.STATUS_ACTIVE);
        lesson.setTier(AiGenLesson.TIER_MECHANICAL);
        lesson.setAppliesTo(appliesTo);
        lesson.setInjectionCount(0);
        return lesson;
    }

    private void given(AiGenLesson... lessons) {
        when(repository.findByStatusInOrderByCreatedAtDesc(anyList()))
                .thenReturn(List.of(lessons));
    }

    @Test
    void disabledSwitchYieldsNothing() {
        given(lesson("1", "ChartPro 的 grids 必须是 array。", List.of("page_generate")));
        properties.getLessons().setEnabled(false);
        assertThat(selector().select("act", "page_generate", "做一个图表页", null, 5)).isEmpty();
    }

    @Test
    void sceneMustBeWhitelisted() {
        given(lesson("1", "ChartPro 的 grids 必须是 array。", List.of("page_generate")));
        assertThat(selector().select("act", "page_modify", "改标题", null, 5)).isEmpty();
        assertThat(selector().select("act", "page_generate", "做一个图表页", null, 5)).hasSize(1);
    }

    /** reason 层只认 agent：把页面生成规则漏进决策消息会挤占 256 token 的输出预算 */
    @Test
    void reasonLayerOnlyTakesAgentScopedLessons() {
        given(lesson("1", "新建页面必须先 confirm_plan。", List.of("agent")),
                lesson("2", "ChartPro 的 grids 必须是 array。", List.of("page_generate")));
        List<AiGenLesson> picked = selector().select("reason", "agent", "做个页面", null, 5);
        assertThat(picked).extracting(AiGenLesson::getId).containsExactly("1");
    }

    @Test
    void keywordGateBlocksUnrelatedLessons() {
        AiGenLesson paging = lesson("1", "分页参数写在 Pagination 子元素上。",
                List.of("page_generate"));
        paging.setWhenKeywords(List.of("分页", "翻页"));
        given(paging);

        assertThat(selector().select("act", "page_generate", "做一个营收指标卡", null, 5)).isEmpty();
        assertThat(selector().select("act", "page_generate", "做一个带分页的明细表", null, 5)).hasSize(1);
    }

    /** 组件闸门：页面里没有这个组件，就不该注入针对它的规则 */
    @Test
    void componentGateSkipsWhenComponentAbsent() throws Exception {
        AiGenLesson chart = lesson("1", "ChartPro 的 grids 必须是 array。", List.of("page_modify"));
        chart.setComponent("ChartPro");
        given(chart);

        JsonNode tableOnly = mapper.readTree("""
                {"elementsMap": {"t": {"type": "TablePro"}}}
                """);
        JsonNode withChart = mapper.readTree("""
                {"elementsMap": {"c": {"type": "ChartPro"}}}
                """);

        assertThat(selector().select("act", "page_modify", "改一下", tableOnly, 5)).isEmpty();
        assertThat(selector().select("act", "page_modify", "改一下", withChart, 5)).hasSize(1);
    }

    /** 空页面不做组件闸门：从零生成时类型集合必然为空，加了闸门就永远不注入 */
    @Test
    void emptySchemaDoesNotBlockByComponent() {
        AiGenLesson chart = lesson("1", "ChartPro 的 grids 必须是 array。", List.of("page_generate"));
        chart.setComponent("ChartPro");
        given(chart);
        assertThat(selector().select("act", "page_generate", "做个图表页", null, 5)).hasSize(1);
    }

    @Test
    void dedupesIdenticalText() {
        given(lesson("1", "ChartPro 的 grids 必须是 array。", List.of("page_generate")),
                lesson("2", "ChartPro 的 grids 必须是 array。", List.of("page_generate")));
        assertThat(selector().select("act", "page_generate", "x", null, 5)).hasSize(1);
    }

    @Test
    void respectsMax() {
        given(lesson("1", "a 规则必须遵守第一条。", List.of("page_generate")),
                lesson("2", "b 规则必须遵守第二条。", List.of("page_generate")),
                lesson("3", "c 规则必须遵守第三条。", List.of("page_generate")));
        assertThat(selector().select("act", "page_generate", "x", null, 2)).hasSize(2);
    }

    /** 注入次数少的优先：新规则才有机会拿到样本，否则效果回写永远 pending */
    @Test
    void prefersLeastInjectedFirst() {
        AiGenLesson many = lesson("1", "老规则必须遵守内容一。", List.of("page_generate"));
        many.setInjectionCount(500);
        AiGenLesson few = lesson("2", "新规则必须遵守内容二。", List.of("page_generate"));
        few.setInjectionCount(1);
        given(many, few);

        List<AiGenLesson> picked = selector().select("act", "page_generate", "x", null, 5);
        assertThat(picked).extracting(AiGenLesson::getId).containsExactly("2", "1");
    }

    /** 读库失败必须降级为"不注入"，不能让生成失败 */
    @Test
    void repositoryFailureDegradesToEmpty() {
        when(repository.findByStatusInOrderByCreatedAtDesc(anyList()))
                .thenThrow(new IllegalStateException("mongo down"));
        assertThat(selector().select("act", "page_generate", "x", null, 5)).isEmpty();
    }

    @Test
    void componentTypesReadsBothElementsAndMap() throws Exception {
        JsonNode schema = mapper.readTree("""
                {
                  "elementsMap": {"a": {"type": "DataCard"}},
                  "elements": [{"id": "r", "type": "PageContainer", "elements": [
                    {"id": "b", "type": "TablePro"}
                  ]}]
                }
                """);
        assertThat(LessonSelector.componentTypes(schema))
                .containsExactlyInAnyOrder("DataCard", "PageContainer", "TablePro");
    }
}
