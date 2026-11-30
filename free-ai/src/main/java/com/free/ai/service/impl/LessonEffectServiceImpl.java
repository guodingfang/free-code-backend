package com.free.ai.service.impl;

import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenLesson;
import com.free.ai.model.document.AiGenMetric;
import com.free.ai.repository.AiGenLessonRepository;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.semantic.LessonSelector;
import com.free.ai.service.LessonEffectService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 效果回写实现。
 * <p>
 * 三个刻意的设计：
 * <ol>
 *   <li><b>只看真实流量</b>（{@code source=user}）。评测流量跑的是固定题库，
 *       同一批题反复跑会让"命中率"看起来异常稳定，从而把真实波动掩盖掉。</li>
 *   <li><b>样本不足就 pending，不给结论</b>。30 条以下的注入组，
 *       正负 2pt 完全可能是噪声 —— 而"噪声当成有效"会让系统不断固化错误规则。</li>
 *   <li><b>只有变差才自动退役</b>。变好不自动做什么（不升权、不合并），
 *       因为"变差"的代价是不对称的：一条错规则会跟着每一次生成。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LessonEffectServiceImpl implements LessonEffectService {

    /** 观察期：规则激活后至少观察 7 天再判 */
    private static final int OBSERVE_DAYS = 7;

    /** 计算基线时回看的窗口 */
    private static final int BASELINE_DAYS = 7;

    /** 一次最多扫多少条指标；与看板口径一致，避免这里变成慢查询 */
    private static final int MAX_ROWS = 2000;

    private final AiGenLessonRepository lessonRepository;
    private final AiGenMetricRepository metricRepository;
    private final LessonSelector lessonSelector;
    private final AiProperties properties;

    @Override
    public Map<String, Object> writebackEffects() {
        LocalDateTime now = LocalDateTime.now();
        AiProperties.Lessons config = properties.getLessons();
        int minSamples = config == null ? 30 : Math.max(1, config.getEffectMinSamples());
        double threshold = config == null ? 0.02 : config.getEffectThreshold();

        int checked = 0;
        int effective = 0;
        int noEffect = 0;
        int worse = 0;
        int pending = 0;
        int retired = 0;

        List<AiGenLesson> active = lessonRepository.findByStatusOrderByCreatedAtDesc(
                AiGenLesson.STATUS_ACTIVE);
        if (active == null || active.isEmpty()) {
            return summary(0, 0, 0, 0, 0, 0);
        }
        // 一次取窗口内全部指标，避免每条规则各查一次
        List<AiGenMetric> rows = safeQuery(now.minusDays(BASELINE_DAYS + OBSERVE_DAYS + 30));

        for (AiGenLesson lesson : active) {
            if (lesson.getId() == null) {
                continue;
            }
            LocalDateTime activatedAt = lesson.getActivatedAt() == null
                    ? lesson.getCreatedAt() : lesson.getActivatedAt();
            if (activatedAt == null || activatedAt.isAfter(now.minusDays(OBSERVE_DAYS))) {
                pending++;
                continue;
            }
            if (lesson.getTargetCodes() == null || lesson.getTargetCodes().isEmpty()) {
                // 没有目标码就没有可度量的对象（例如"评测断言"类规则）：
                // 给 unknown 而不是 no_effect，后者的语义是"测过且没用"。
                lesson.setVerdict(AiGenLesson.VERDICT_UNKNOWN);
                lesson.setVerdictAt(now);
                lessonRepository.save(lesson);
                pending++;
                continue;
            }
            checked++;

            Window baseline = window(rows, activatedAt.minusDays(BASELINE_DAYS), activatedAt);
            Window injected = window(rows, activatedAt, now, lesson.getId());

            lesson.setInjectionCount(injected.hit);
            if (injected.hit < minSamples || baseline.total == 0) {
                lesson.setVerdict(AiGenLesson.VERDICT_PENDING);
                lesson.setVerdictAt(now);
                lesson.setEffectSamples(injected.hit);
                lessonRepository.save(lesson);
                pending++;
                continue;
            }

            double baseRate = (double) baseline.hit / baseline.total;
            double effectRate = (double) injected.hit / injected.total;
            // 改善 = 目标错误率下降。用减法而不是比值：2pt 是绝对幅度，
            // 比值在低基数（0.5% → 0.3%）下会放大成"改善 40%"，读起来像重大成果。
            double delta = baseRate - effectRate;

            lesson.setBaselineRate(round(baseRate));
            lesson.setEffectRate(round(effectRate));
            lesson.setEffectSamples(injected.hit);
            lesson.setVerdictAt(now);
            lesson.setVerdict(verdictOf(delta, threshold));
            switch (lesson.getVerdict()) {
                case AiGenLesson.VERDICT_EFFECTIVE -> effective++;
                case AiGenLesson.VERDICT_WORSE -> {
                    worse++;
                    // 变差即退役：这是唯一自动的处置动作，方向是保守的
                    lesson.setStatus(AiGenLesson.STATUS_RETIRED);
                    lesson.setRetiredAt(now);
                    lesson.setRetiredReason("effect-regression");
                    retired++;
                }
                default -> noEffect++;
            }
            lessonRepository.save(lesson);
            log.info("规则效果回写 id={} kind={} 错误率 {} → {} 裁决={}", lesson.getId(),
                    lesson.getKind(), lesson.getBaselineRate(), lesson.getEffectRate(),
                    lesson.getVerdict());
        }
        if (retired > 0) {
            // 有规则被退役，缓存必须立刻失效，否则它还会继续被注入到下一次生成
            lessonSelector.invalidate();
        }
        return summary(checked, effective, noEffect, worse, pending, retired);
    }

    /**
     * 统计一个时间窗内的"目标错误发生情况"。
     *
     * @param lessonId 非空时只统计注入了这条规则的样本；为空时统计全部
     */
    private static Window window(List<AiGenMetric> rows, LocalDateTime from,
                                 LocalDateTime to, String lessonId) {
        Window window = new Window();
        if (rows == null) {
            return window;
        }
        for (AiGenMetric row : rows) {
            if (!AiGenMetric.SOURCE_USER.equals(row.getSource())) {
                continue;
            }
            LocalDateTime at = row.getCreatedAt();
            if (at == null || at.isBefore(from) || !at.isBefore(to)) {
                continue;
            }
            if (lessonId != null && !injected(row, lessonId)) {
                continue;
            }
            window.total++;
            if (hitTarget(row)) {
                window.hit++;
            }
        }
        return window;
    }

    private static Window window(List<AiGenMetric> rows, LocalDateTime from, LocalDateTime to) {
        return window(rows, from, to, null);
    }

    private static boolean injected(AiGenMetric row, String lessonId) {
        return row.getLessonIds() != null && row.getLessonIds().contains(lessonId);
    }

    /**
     * 这条样本是否发生了目标错误。
     * <p>
     * 只看 {@code errorCodes}：失败样本（超时/空响应）根本没有 errorCodes，
     * 把它们算成"发生了目标错误"会让规则看起来永远无效，从而被误退役。
     */
    private static boolean hitTarget(AiGenMetric row) {
        return row.getErrorCodes() != null && !row.getErrorCodes().isEmpty();
    }

    private static String verdictOf(double delta, double threshold) {
        if (delta >= threshold) {
            return AiGenLesson.VERDICT_EFFECTIVE;
        }
        if (delta <= -threshold) {
            return AiGenLesson.VERDICT_WORSE;
        }
        return AiGenLesson.VERDICT_NO_EFFECT;
    }

    private List<AiGenMetric> safeQuery(LocalDateTime since) {
        try {
            List<AiGenMetric> rows =
                    metricRepository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(since);
            if (rows == null) {
                return List.of();
            }
            return rows.size() > MAX_ROWS ? rows.subList(rows.size() - MAX_ROWS, rows.size()) : rows;
        } catch (RuntimeException e) {
            log.warn("规则效果回写读取指标失败: {}", e.getMessage());
            return List.of();
        }
    }

    private static Map<String, Object> summary(int checked, int effective, int noEffect,
                                               int worse, int pending, int retired) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checked", checked);
        result.put("effective", effective);
        result.put("noEffect", noEffect);
        result.put("worse", worse);
        result.put("pending", pending);
        result.put("retired", retired);
        return result;
    }

    private static double round(double value) {
        return Math.round(value * 10000d) / 10000d;
    }

    /** 一个时间窗的计数：total = 参与统计的样本，hit = 其中发生了目标错误的样本 */
    private static final class Window {
        private int total;
        private int hit;
    }
}
