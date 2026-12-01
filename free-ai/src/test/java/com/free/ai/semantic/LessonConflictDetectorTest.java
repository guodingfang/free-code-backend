package com.free.ai.semantic;

import com.free.ai.model.document.AiGenLesson;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 冲突检测。
 * <p>
 * 这里最容易做错的方向是**误报**：把无关的两条规则配成一对，人会学会忽略这个提示，
 * 于是真正危险的那一对就淹在噪音里。所以判定刻意保守：结构相同（同组件同属性）
 * 优先，语义相反必须有足够高的相似度才算。
 */
class LessonConflictDetectorTest {

    private AiGenLesson lesson(String id, String text, String component, String propPath) {
        AiGenLesson lesson = new AiGenLesson();
        lesson.setId(id);
        lesson.setText(text);
        lesson.setComponent(component);
        lesson.setPropPath(propPath);
        lesson.setStatus(AiGenLesson.STATUS_ACTIVE);
        return lesson;
    }

    /** 同组件同属性、要求不同 —— 最硬的一条冲突，无法同时满足 */
    @Test
    void samePropertyDifferentRequirement() {
        List<LessonConflictDetector.Conflict> conflicts = LessonConflictDetector.detect(List.of(
                lesson("a", "ChartPro 的 grids 必须是 array。", "ChartPro", "config.props.grids"),
                lesson("b", "ChartPro 的 grids 必须是 object。", "ChartPro", "config.props.grids")));

        assertThat(conflicts).hasSize(1);
        assertThat(conflicts.get(0).reason()).contains("两种不同要求");
    }

    /** 同组件同属性但说法一致：不是冲突，是重复（去重那层负责，不该报成冲突） */
    @Test
    void samePropertySameRequirementIsNotConflict() {
        assertThat(LessonConflictDetector.detect(List.of(
                lesson("a", "ChartPro 的 grids 必须是 array。", "ChartPro", "config.props.grids"),
                lesson("b", "ChartPro 的 grids 必须是 array。", "ChartPro", "config.props.grids"))))
                .isEmpty();
    }

    /** 不同组件：即便属性名相同也不冲突（DataCard.level 与 ChartPro.level 是两回事） */
    @Test
    void differentComponentsDoNotConflict() {
        assertThat(LessonConflictDetector.detect(List.of(
                lesson("a", "DataCard 的 level 必须是 integer。", "DataCard", "config.props.level"),
                lesson("b", "ChartPro 的 level 必须是 string。", "ChartPro", "config.props.level"))))
                .isEmpty();
    }

    /**
     * 表述接近但内容不一致（「必须用 Tabs」vs「不要用 Tabs」属于这一类）。
     * <p>
     * 刻意只报"请人工确认"而不是断言"这就是矛盾"：中文的"相反"没有可靠算法，
     * 判错的代价是人不再信任这个提示，而漏报的代价只是偶尔多看一眼。
     */
    @Test
    void similarButDifferentTextIsFlaggedForReview() {
        List<LessonConflictDetector.Conflict> conflicts = LessonConflictDetector.detect(List.of(
                lesson("a", "多个图表必须用 Tabs 标签页承载。", null, null),
                lesson("b", "多个图表不要用 Tabs 标签页承载。", null, null)));

        assertThat(conflicts).hasSize(1);
        assertThat(conflicts.get(0).reason()).contains("请人工确认");
    }

    /**
     * 已知边界：措辞差得多的两条相反规则抓不到。
     * <p>
     * 这不是缺陷而是取舍 —— 把阈值调低到能抓住它们，就会开始把无关规则配成一对，
     * 然后人学会忽略这个提示，真正危险的那一对也一起被忽略。
     * 这里把边界写成测试，免得以后有人"顺手放宽"却不知道代价。
     */
    @Test
    void veryDifferentWordingIsNotCaught() {
        assertThat(LessonConflictDetector.detect(List.of(
                lesson("a", "多个图表必须用 Tabs 承载。", null, null),
                lesson("b", "不允许把图表都摊平在页面里，应当分组。", null, null))))
                .isEmpty();
    }

    /** 完全无关的两条规则：不能配对（误报会让人关掉这个功能） */
    @Test
    void unrelatedLessonsDoNotConflict() {
        assertThat(LessonConflictDetector.detect(List.of(
                lesson("a", "ChartPro 的 grids 必须是 array。", "ChartPro", "config.props.grids"),
                lesson("b", "新建页面必须先 confirm_plan 再生成。", null, null))))
                .isEmpty();
    }

    /** 少于两条时直接返回空，不做任何比较 */
    @Test
    void needsAtLeastTwo() {
        assertThat(LessonConflictDetector.detect(List.of())).isEmpty();
        assertThat(LessonConflictDetector.detect(List.of(
                lesson("a", "任意一条规则。", null, null)))).isEmpty();
        assertThat(LessonConflictDetector.detect(null)).isEmpty();
    }

    /** 相似度本身：同一句的两种写法要高，无关句要低 */
    @Test
    void similarityIsSane() {
        double same = LessonConflictDetector.similar(
                "多个图表必须用 Tabs 标签页承载", "多个图表必须用 Tabs 标签页承载");
        assertThat(same).isGreaterThan(0.99);

        double unrelated = LessonConflictDetector.similar(
                "ChartPro 的 grids 必须是 array", "新建页面必须先确认规划");
        assertThat(unrelated).isLessThan(LessonConflictDetector.similarityThreshold());
    }

    /** 空 id 也不能抛：冲突检测是附加信息，不能因为它让预览 500 */
    @Test
    void toleratesNullIds() {
        List<LessonConflictDetector.Conflict> conflicts = LessonConflictDetector.detect(List.of(
                lesson(null, "ChartPro 的 grids 必须是 array。", "ChartPro", "config.props.grids"),
                lesson(null, "ChartPro 的 grids 必须是 object。", "ChartPro", "config.props.grids")));
        assertThat(conflicts).hasSize(1);
        assertThat(conflicts.get(0).aId()).isNull();
    }
}
