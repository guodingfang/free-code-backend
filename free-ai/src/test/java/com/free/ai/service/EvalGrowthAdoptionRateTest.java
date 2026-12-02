package com.free.ai.service;

import com.free.ai.model.document.AiGenMetric;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.service.impl.EvalGrowthServiceImpl;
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
 * 采用率的分母：必须是「上报数」，不能是「成功数」。
 * <p>
 * 为什么值得单测：这两个分母只差一个字段，但读出来的结论完全相反。
 * 用成功数时 {@code reported=6 / success=293} 会显示「采用率 2.05%」，
 * 看起来像质量灾难，真实含义只是「2% 的生成带回了采用数据」。
 * 埋点接得越全、用户越少保存，这个数越失真，而它永远无法回答「质量好不好」。
 * <p>
 * 所以断言分两半：{@code adoptedRate} 只在上报样本内算，
 * {@code reportingCoverage} 单独表示数据完整度。
 */
class EvalGrowthAdoptionRateTest {

    private final AiGenMetricRepository repository = mock(AiGenMetricRepository.class);
    private final com.free.ai.repository.AiQualityItemRepository itemRepository =
            mock(com.free.ai.repository.AiQualityItemRepository.class);
    private final EvalGrowthServiceImpl service = new EvalGrowthServiceImpl(repository, itemRepository);

    private AiGenMetric metric(String adoption, String outcome) {
        AiGenMetric item = new AiGenMetric();
        item.setScene("page_generate");
        item.setSource("user");
        item.setOutcome(outcome);
        item.setAdoption(adoption);
        item.setCreatedAt(LocalDateTime.now().minusHours(1));
        return item;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> adoptionOf(List<AiGenMetric> rows) {
        when(repository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(any(LocalDateTime.class)))
                .thenReturn(rows);
        Map<String, Object> summary = service.summary(7, null, false);
        return (Map<String, Object>) summary.get("adoption");
    }

    /** 10 次成功里只有 2 次带回采用结论：采用率应是 100%，覆盖率 20% */
    @Test
    void adoptionRateDividesByReportedNotBySuccess() {
        List<AiGenMetric> rows = new ArrayList<>();
        rows.add(metric(AiGenMetric.ADOPTION_AS_IS, AiGenMetric.OUTCOME_SUCCESS));
        rows.add(metric(AiGenMetric.ADOPTION_EDITED, AiGenMetric.OUTCOME_SUCCESS));
        // 另外 8 次成功但没上报（用户没保存 / 还没来得及保存）
        for (int i = 0; i < 8; i++) {
            rows.add(metric(null, AiGenMetric.OUTCOME_SUCCESS));
        }

        Map<String, Object> adoption = adoptionOf(rows);

        assertThat(adoption.get("reported")).isEqualTo(2);
        // 两个上报的都被采用了 → 100%。旧口径（除以 success=10）会给 0.2，
        // 那正是把"数据不全"误读成"质量差"的算法。
        assertThat(adoption.get("adoptedRate")).isEqualTo(1.0);
        assertThat(adoption.get("reportingCoverage")).isEqualTo(0.2);
    }

    /** discarded 也在分母里：它同样是"用户做过的处置"，只是没被采用 */
    @Test
    void discardedCountsInDenominator() {
        List<AiGenMetric> rows = new ArrayList<>();
        rows.add(metric(AiGenMetric.ADOPTION_AS_IS, AiGenMetric.OUTCOME_SUCCESS));
        rows.add(metric(AiGenMetric.ADOPTION_EDITED, AiGenMetric.OUTCOME_SUCCESS));
        rows.add(metric(AiGenMetric.ADOPTION_DISCARDED, AiGenMetric.OUTCOME_SUCCESS));

        Map<String, Object> adoption = adoptionOf(rows);

        assertThat(adoption.get("reported")).isEqualTo(3);
        assertThat(adoption.get("discardedCount")).isEqualTo(1);
        // (asIs 1 + edited 1) / reported 3，丢弃的那次把比率拉了下来 —— 这是对的
        assertThat(adoption.get("adoptedRate")).isEqualTo(0.6667);
    }

    /** 零上报：三个字段全给 null（不是 0），前端据此显示"还没接埋点" */
    @Test
    void zeroReportedGivesNullRateNotZero() {
        List<AiGenMetric> rows = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            rows.add(metric(null, AiGenMetric.OUTCOME_SUCCESS));
        }

        Map<String, Object> adoption = adoptionOf(rows);

        assertThat(adoption.get("reported")).isEqualTo(0);
        assertThat(adoption.get("adoptedRate")).isNull();
        assertThat(adoption.get("asIsRate")).isNull();
        // 覆盖率也是 null 而不是 0：0/5 在算术上是 0，但语义是"没有判断过"，
        // 不是"判断过且全部没采用"。给 0 会让接入埋点那天凭空出现一次
        // "覆盖率从 0 涨到 2.4%"的假改善（实测 11-21/23/25 就是这种窗口）。
        assertThat(adoption.get("reportingCoverage")).isNull();
    }

    /**
     * 覆盖率夹到 1：失败样本也可能被上报（用户对超时结果点"重来"→ discarded），
     * 那样 reported 会超过 success，不夹取会显示 >100%。
     */
    @Test
    void coverageIsCappedAtOne() {
        List<AiGenMetric> rows = new ArrayList<>();
        rows.add(metric(AiGenMetric.ADOPTION_DISCARDED, AiGenMetric.OUTCOME_TIMEOUT));
        rows.add(metric(AiGenMetric.ADOPTION_DISCARDED, AiGenMetric.OUTCOME_SUCCESS));

        Map<String, Object> adoption = adoptionOf(rows);

        assertThat(adoption.get("reported")).isEqualTo(2);
        assertThat(adoption.get("reportingCoverage")).isEqualTo(1.0);
    }

    /** 评测流量必须排除：跑三轮全量评测就把线上采用率淹了 */
    @Test
    void evalTrafficExcludedByDefault() {
        List<AiGenMetric> rows = new ArrayList<>();
        AiGenMetric evalRow = metric(AiGenMetric.ADOPTION_AS_IS, AiGenMetric.OUTCOME_SUCCESS);
        evalRow.setSource(AiGenMetric.SOURCE_EVAL);
        rows.add(evalRow);
        rows.add(metric(AiGenMetric.ADOPTION_DISCARDED, AiGenMetric.OUTCOME_SUCCESS));

        Map<String, Object> adoption = adoptionOf(rows);

        // 评测那条被剔掉，只剩玩家的 1 条 discarded
        assertThat(adoption.get("reported")).isEqualTo(1);
        assertThat(adoption.get("asIsCount")).isEqualTo(0);
        assertThat(adoption.get("discardedCount")).isEqualTo(1);
        assertThat(adoption.get("adoptedRate")).isEqualTo(0.0);
    }
}
