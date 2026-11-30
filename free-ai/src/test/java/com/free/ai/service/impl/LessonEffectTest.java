package com.free.ai.service.impl;

import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenLesson;
import com.free.ai.model.document.AiGenMetric;
import com.free.ai.repository.AiGenLessonRepository;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.semantic.LessonSelector;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 效果回写：这是「自成长」有没有闭上的唯一证据。
 * <p>
 * 三个必须锁住的点，每一个都对应一次"看起来在工作、其实没在工作"：
 * <ol>
 *   <li><b>按目标码匹配</b>，不是"任意错误"。否则一条针对 {@code NO_DATA_BINDING}
 *       的规则会因为别处多了几个 {@code PROP_TYPE} 而看起来无效。</li>
 *   <li><b>没有目标码给 unmeasurable</b>，不是 pending。pending 会让人一直等
 *       一个永远不会来的结论。</li>
 *   <li><b>变差自动退役</b>。这是唯一的自动处置动作，且方向必须是保守的。</li>
 * </ol>
 */
class LessonEffectTest {

    private final AiGenLessonRepository lessonRepository = mock(AiGenLessonRepository.class);
    private final AiGenMetricRepository metricRepository = mock(AiGenMetricRepository.class);
    private final LessonSelector selector = mock(LessonSelector.class);
    private final AiProperties properties = new AiProperties();

    private LessonEffectServiceImpl service() {
        return new LessonEffectServiceImpl(lessonRepository, metricRepository, selector, properties);
    }

    private AiGenLesson lesson(String id, List<String> targetCodes) {
        AiGenLesson lesson = new AiGenLesson();
        lesson.setId(id);
        lesson.setKind(AiGenLesson.KIND_DATA_BINDING);
        lesson.setStatus(AiGenLesson.STATUS_ACTIVE);
        lesson.setTargetCodes(targetCodes);
        lesson.setInjectionCount(0);
        // 激活 10 天前，满足 7 天观察期
        lesson.setActivatedAt(LocalDateTime.now().minusDays(10));
        lesson.setCreatedAt(LocalDateTime.now().minusDays(10));
        return lesson;
    }

    private AiGenMetric metric(int daysAgo, List<String> lessonIds, List<String> errorCodes) {
        AiGenMetric row = new AiGenMetric();
        row.setSource(AiGenMetric.SOURCE_USER);
        row.setScene("page_generate_from_plan");
        row.setCreatedAt(LocalDateTime.now().minusDays(daysAgo));
        row.setLessonIds(lessonIds);
        row.setErrorCodes(errorCodes);
        return row;
    }

    private void given(AiGenLesson lesson, List<AiGenMetric> rows) {
        when(lessonRepository.findByStatusOrderByCreatedAtDesc(AiGenLesson.STATUS_ACTIVE))
                .thenReturn(List.of(lesson));
        when(metricRepository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(any()))
                .thenReturn(new ArrayList<>(rows));
        when(lessonRepository.save(any(AiGenLesson.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    /** 注入组目标错误明显更少 → effective */
    @Test
    void lowerTargetErrorRateIsEffective() {
        AiGenLesson target = lesson("l1", List.of("NO_DATA_BINDING"));
        List<AiGenMetric> rows = new ArrayList<>();
        // 基线窗（激活前 7 天）：10 条里 6 条命中目标码
        for (int i = 0; i < 10; i++) {
            rows.add(metric(12, List.of(), i < 6 ? List.of("NO_DATA_BINDING") : List.of()));
        }
        // 注入窗：40 条里 4 条命中
        for (int i = 0; i < 40; i++) {
            rows.add(metric(5, List.of("l1"), i < 4 ? List.of("NO_DATA_BINDING") : List.of()));
        }
        given(target, rows);

        Map<String, Object> result = service().writebackEffects();

        assertThat(target.getVerdict()).isEqualTo(AiGenLesson.VERDICT_EFFECTIVE);
        assertThat(target.getBaselineRate()).isEqualTo(0.6);
        assertThat(target.getEffectRate()).isEqualTo(0.1);
        assertThat(result.get("effective")).isEqualTo(1);
        assertThat(result.get("retired")).isEqualTo(0);
    }

    /** 变差 → 自动退役：唯一的自动处置，方向保守 */
    @Test
    void higherTargetErrorRateIsRetiredAutomatically() {
        AiGenLesson target = lesson("l2", List.of("NO_DATA_BINDING"));
        List<AiGenMetric> rows = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            rows.add(metric(12, List.of(), i < 1 ? List.of("NO_DATA_BINDING") : List.of()));
        }
        for (int i = 0; i < 40; i++) {
            rows.add(metric(5, List.of("l2"), i < 20 ? List.of("NO_DATA_BINDING") : List.of()));
        }
        given(target, rows);

        Map<String, Object> result = service().writebackEffects();

        assertThat(target.getVerdict()).isEqualTo(AiGenLesson.VERDICT_WORSE);
        assertThat(target.getStatus()).isEqualTo(AiGenLesson.STATUS_RETIRED);
        assertThat(target.getRetiredReason()).isEqualTo("effect-regression");
        assertThat(result.get("retired")).isEqualTo(1);
    }

    /**
     * 无关错误不算命中。
     * <p>
     * 这条不锁，效果回写会把"任意错误率"当成"目标错误率"，
     * 一条好规则会因为别处多出来的 {@code PROP_TYPE} 被判成无效甚至更差。
     */
    @Test
    void unrelatedErrorCodesDoNotCount() {
        AiGenLesson target = lesson("l3", List.of("NO_DATA_BINDING"));
        List<AiGenMetric> rows = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            rows.add(metric(12, List.of(), List.of()));
        }
        // 注入组每条都有错，但全是 PROP_TYPE —— 与这条规则无关
        for (int i = 0; i < 40; i++) {
            rows.add(metric(5, List.of("l3"), List.of("PROP_TYPE", "UNKNOWN_PROP")));
        }
        given(target, rows);

        service().writebackEffects();

        // 两组的"目标错误"都是 0 → 无差异，判 no_effect，绝不是 worse
        assertThat(target.getVerdict()).isEqualTo(AiGenLesson.VERDICT_NO_EFFECT);
        assertThat(target.getStatus()).isEqualTo(AiGenLesson.STATUS_ACTIVE);
    }

    /** 没有目标码 → unmeasurable（不是 pending），并写清原因 */
    @Test
    void noTargetCodesIsUnmeasurable() {
        AiGenLesson target = lesson("l4", List.of());
        given(target, List.of());

        Map<String, Object> result = service().writebackEffects();

        assertThat(target.getVerdict()).isEqualTo(AiGenLesson.VERDICT_UNMEASURABLE);
        assertThat(target.getEffectNote()).isNotBlank();
        assertThat(result.get("checked")).isEqualTo(0);
    }

    /** 样本不足 → pending（这才是"还没观察够"该用的值） */
    @Test
    void smallSampleStaysPending() {
        AiGenLesson target = lesson("l5", List.of("NO_DATA_BINDING"));
        List<AiGenMetric> rows = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            rows.add(metric(12, List.of(), List.of("NO_DATA_BINDING")));
        }
        for (int i = 0; i < 5; i++) {
            rows.add(metric(5, List.of("l5"), List.of()));
        }
        given(target, rows);

        service().writebackEffects();

        assertThat(target.getVerdict()).isEqualTo(AiGenLesson.VERDICT_PENDING);
        assertThat(target.getEffectSamples()).isEqualTo(5);
    }

    /** 观察期没满 → 不动它（避免刚激活就下结论） */
    @Test
    void skipsLessonsStillInObservationWindow() {
        AiGenLesson target = lesson("l6", List.of("NO_DATA_BINDING"));
        target.setActivatedAt(LocalDateTime.now().minusDays(1));
        given(target, List.of());

        service().writebackEffects();

        assertThat(target.getVerdict()).isNull();
    }

    /** 评测流量不参与：它跑固定题库，会把真实波动掩盖成"稳定" */
    @Test
    void ignoresEvalTraffic() {
        AiGenLesson target = lesson("l7", List.of("NO_DATA_BINDING"));
        List<AiGenMetric> rows = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            AiGenMetric row = metric(5, List.of("l7"), List.of("NO_DATA_BINDING"));
            row.setSource(AiGenMetric.SOURCE_EVAL);
            rows.add(row);
        }
        given(target, rows);

        service().writebackEffects();

        assertThat(target.getVerdict()).isEqualTo(AiGenLesson.VERDICT_PENDING);
        assertThat(target.getEffectSamples()).isEqualTo(0);
    }
}
