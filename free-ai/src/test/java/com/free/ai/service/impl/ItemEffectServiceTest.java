package com.free.ai.service.impl;

import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenMetric;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.repository.AiQualityItemRepository;
import com.free.ai.semantic.ItemSelector;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 效果回写。
 * <p>
 * 这一环最容易"看起来在转、其实没转"。四条被锁住的口径：
 * <ol>
 *   <li>只看真实流量 —— 评测跑固定题库，会把真实波动掩盖掉；</li>
 *   <li>按目标码匹配 —— 早期是"有错误就算命中"，度量成了"任意错误率"；</li>
 *   <li>样本不足给 pending，不给结论；</li>
 *   <li>只有变差才自动退役，**且只对机械自动项** —— 人写的东西被机器悄悄关掉，
 *       比它一直无效更糟。</li>
 * </ol>
 */
class ItemEffectServiceTest {

    private final AiQualityItemRepository itemRepository = mock(AiQualityItemRepository.class);
    private final AiGenMetricRepository metricRepository = mock(AiGenMetricRepository.class);
    private final ItemSelector selector = mock(ItemSelector.class);
    private final AiProperties properties = new AiProperties();

    private final Map<String, AiQualityItem> store = new HashMap<>();
    private final List<AiGenMetric> metrics = new ArrayList<>();

    private ItemEffectServiceImpl service() {
        when(itemRepository.findByStatusOrderByCreatedAtDesc(AiQualityItem.STATUS_ACTIVE))
                .thenAnswer(inv -> new ArrayList<>(store.values()).stream()
                        .filter(item -> AiQualityItem.STATUS_ACTIVE.equals(item.getStatus()))
                        .toList());
        doAnswer(inv -> {
            AiQualityItem item = inv.getArgument(0);
            store.put(item.getId(), item);
            return item;
        }).when(itemRepository).save(any(AiQualityItem.class));
        when(metricRepository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(any()))
                .thenAnswer(inv -> metrics);
        return new ItemEffectServiceImpl(itemRepository, metricRepository, selector, properties);
    }

    private AiQualityItem seed(String id, String source, List<String> targetCodes,
                               int daysAgo) {
        AiQualityItem item = new AiQualityItem();
        item.setId(id);
        item.setType(AiQualityItem.TYPE_RULE);
        item.setStatus(AiQualityItem.STATUS_ACTIVE);
        item.setSource(source);
        item.setText("ChartPro 的 grids 必须是 array。");
        item.setTargetCodes(targetCodes);
        item.setCreatedAt(LocalDateTime.now().minusDays(daysAgo));
        item.setActivatedAt(LocalDateTime.now().minusDays(daysAgo));
        item.setVerdict(AiQualityItem.VERDICT_PENDING);
        store.put(id, item);
        return item;
    }

    /** 一条真实流量样本；{@code injected} 为空表示基线组 */
    private void metric(LocalDateTime at, List<String> injected, List<String> errorCodes) {
        AiGenMetric row = new AiGenMetric();
        row.setSource(AiGenMetric.SOURCE_USER);
        row.setOutcome(AiGenMetric.OUTCOME_SUCCESS);
        row.setScene("page_generate");
        row.setCreatedAt(at);
        row.setLessonIds(injected);
        row.setErrorCodes(errorCodes);
        row.setErrorCount(errorCodes == null ? 0 : errorCodes.size());
        metrics.add(row);
    }

    private static Map<String, Object> intsToMap(Object result) {
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) result;
        return map;
    }

    /** 观察期末满 7 天就判不了：一天的样本不足以排除偶然 */
    @Test
    void skipsItemsStillInObservationWindow() {
        seed("i1", AiQualityItem.SOURCE_AUTO_METRIC, List.of("PROP_TYPE"), 1);
        Map<String, Object> result = intsToMap(service().writebackEffects());
        assertThat(result.get("pending")).isEqualTo(1);
        assertThat(result.get("checked")).isEqualTo(0);
        assertThat(store.get("i1").getVerdict()).isEqualTo(AiQualityItem.VERDICT_PENDING);
    }

    /**
     * 没有目标码 = 不可度量，给 unmeasurable 而不是 pending。
     * <p>
     * pending 的语义是"样本还不够"，会让人一直等一个永远不会来的结论。
     */
    @Test
    void noTargetCodesYieldsUnmeasurable() {
        seed("i1", AiQualityItem.SOURCE_AUTO_EVAL, List.of(), 10);
        service().writebackEffects();

        AiQualityItem item = store.get("i1");
        assertThat(item.getVerdict()).isEqualTo(AiQualityItem.VERDICT_UNMEASURABLE);
        assertThat(item.getEffectNote()).isNotNull();
    }

    /** 注入组样本不够 30 条不下结论 */
    @Test
    void insufficientSamplesStayPending() {
        seed("i1", AiQualityItem.SOURCE_AUTO_METRIC, List.of("PROP_TYPE"), 10);
        for (int i = 0; i < 5; i++) {
            metric(LocalDateTime.now().minusDays(2), List.of("i1"), List.of("PROP_TYPE"));
        }
        service().writebackEffects();

        AiQualityItem item = store.get("i1");
        assertThat(item.getVerdict()).isEqualTo(AiQualityItem.VERDICT_PENDING);
        assertThat(item.getEffectSamples()).isEqualTo(5);
    }

    /** 错误率明显下降 → effective */
    @Test
    void improvementIsEffective() {
        seed("i1", AiQualityItem.SOURCE_AUTO_METRIC, List.of("PROP_TYPE"), 10);
        LocalDateTime activated = store.get("i1").getActivatedAt();
        // 基线窗口：10 条里 8 条有目标错误
        for (int i = 0; i < 10; i++) {
            metric(activated.minusDays(3), List.of(),
                    i < 8 ? List.of("PROP_TYPE") : List.of());
        }
        // 注入窗口：40 条里 4 条有目标错误
        for (int i = 0; i < 40; i++) {
            metric(activated.plusHours(1 + i), List.of("i1"),
                    i < 4 ? List.of("PROP_TYPE") : List.of());
        }
        Map<String, Object> result = intsToMap(service().writebackEffects());

        assertThat(result.get("effective")).isEqualTo(1);
        AiQualityItem item = store.get("i1");
        assertThat(item.getVerdict()).isEqualTo(AiQualityItem.VERDICT_EFFECTIVE);
        // 连续有效次数：强化（毕业）的门槛
        assertThat(item.getEffectiveStreak()).isEqualTo(1);
    }

    /**
     * 变差 → 自动退役，但**只对机械自动项**。
     * <p>
     * 人写的东西被机器悄悄关掉，比它一直无效更糟 —— 人会以为它还在生效。
     */
    @Test
    void regressionRetiresOnlyAutoManagedItems() {
        seed("auto", AiQualityItem.SOURCE_AUTO_METRIC, List.of("PROP_TYPE"), 10);
        seed("human", AiQualityItem.SOURCE_MANUAL, List.of("PROP_TYPE"), 10);
        LocalDateTime activated = store.get("auto").getActivatedAt();

        // 基线很干净
        for (int i = 0; i < 10; i++) {
            metric(activated.minusDays(3), List.of(), List.of());
        }
        // 注入后大量目标错误
        for (int i = 0; i < 40; i++) {
            metric(activated.plusHours(1 + i), List.of("auto", "human"),
                    i < 30 ? List.of("PROP_TYPE") : List.of());
        }
        service().writebackEffects();

        assertThat(store.get("auto").getStatus()).isEqualTo(AiQualityItem.STATUS_RETIRED);
        assertThat(store.get("auto").getRetiredReason()).isEqualTo("effect-regression");
        assertThat(store.get("auto").getEffectiveStreak()).isZero();

        // 人写的只标裁决，不自动关
        assertThat(store.get("human").getStatus()).isEqualTo(AiQualityItem.STATUS_ACTIVE);
        assertThat(store.get("human").getVerdict()).isEqualTo(AiQualityItem.VERDICT_WORSE);
    }

    /**
     * 必须按目标码匹配。
     * <p>
     * 早期实现是"errorCodes 非空即算命中"，于是度量的其实是"任意错误率"：
     * 一条针对 NO_DATA_BINDING 的项，会因为别处多了几个 PROP_TYPE 而看起来"没用"。
     */
    @Test
    void onlyMatchingTargetCodesCount() {
        seed("i1", AiQualityItem.SOURCE_AUTO_METRIC, List.of("NO_DATA_BINDING"), 10);
        LocalDateTime activated = store.get("i1").getActivatedAt();
        for (int i = 0; i < 10; i++) {
            metric(activated.minusDays(3), List.of(), List.of("NO_DATA_BINDING"));
        }
        // 注入组里全是无关错误（PROP_TYPE），不该算成"目标错误仍高"
        for (int i = 0; i < 40; i++) {
            metric(activated.plusHours(1 + i), List.of("i1"),
                    i < 30 ? List.of("PROP_TYPE") : List.of());
        }
        service().writebackEffects();

        AiQualityItem item = store.get("i1");
        // 目标错误率 100% → 0%：是有效，而不是"没效果"
        assertThat(item.getVerdict()).isEqualTo(AiQualityItem.VERDICT_EFFECTIVE);
        assertThat(item.getEffectRate()).isEqualTo(0.0);
    }

    /** 评测流量不参与：跑固定题库会让命中率看起来异常稳定，把真实波动掩盖掉 */
    @Test
    void ignoresEvalTraffic() {
        seed("i1", AiQualityItem.SOURCE_AUTO_METRIC, List.of("PROP_TYPE"), 10);
        LocalDateTime activated = store.get("i1").getActivatedAt();
        for (int i = 0; i < 10; i++) {
            metric(activated.minusDays(3), List.of(), List.of("PROP_TYPE"));
        }
        // 只有评测流量 —— 一条都不能算进注入组
        for (int i = 0; i < 40; i++) {
            AiGenMetric row = new AiGenMetric();
            row.setSource(AiGenMetric.SOURCE_EVAL);
            row.setCreatedAt(activated.plusHours(1 + i));
            row.setLessonIds(List.of("i1"));
            row.setErrorCodes(List.of("PROP_TYPE"));
            metrics.add(row);
        }
        service().writebackEffects();

        assertThat(store.get("i1").getEffectSamples()).isZero();
        assertThat(store.get("i1").getVerdict()).isEqualTo(AiQualityItem.VERDICT_PENDING);
    }

    /** 只有真正注入了这条的样本才算注入组：别的样本进来会稀释结论 */
    @Test
    void samplesWithoutInjectionAreNotCountedAsInjected() {
        seed("i1", AiQualityItem.SOURCE_AUTO_METRIC, List.of("PROP_TYPE"), 10);
        LocalDateTime activated = store.get("i1").getActivatedAt();
        for (int i = 0; i < 10; i++) {
            metric(activated.minusDays(3), List.of(), List.of("PROP_TYPE"));
        }
        for (int i = 0; i < 40; i++) {
            // 注入了别的项，不是 i1
            metric(activated.plusHours(1 + i), List.of("other"), List.of());
        }
        service().writebackEffects();
        assertThat(store.get("i1").getEffectSamples()).isZero();
    }

    /** 没有任何生效项时不该报错，也不该查指标表 */
    @Test
    void emptyLedgerReturnsZeroSummary() {
        Map<String, Object> result = intsToMap(service().writebackEffects());
        assertThat(result.get("checked")).isEqualTo(0);
        assertThat(result.get("pending")).isEqualTo(0);
    }

    /** 读指标失败要降级成"这轮不判"，而不是让定时任务炸掉 */
    @Test
    void metricFailureDegradesToEmpty() {
        seed("i1", AiQualityItem.SOURCE_AUTO_METRIC, List.of("PROP_TYPE"), 10);
        ItemEffectServiceImpl service = service();
        when(metricRepository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(any(LocalDateTime.class)))
                .thenThrow(new IllegalStateException("mongo down"));

        // 不抛异常，项停在 pending（样本数为 0），不会因为一次读库失败被判成"无效"
        Map<String, Object> result = intsToMap(service.writebackEffects());
        assertThat(result.get("pending")).isEqualTo(1);
        assertThat(result.get("effective")).isEqualTo(0);
        assertThat(result.get("worse")).isEqualTo(0);
        assertThat(store.get("i1").getVerdict()).isEqualTo(AiQualityItem.VERDICT_PENDING);
        assertThat(store.get("i1").getStatus()).isEqualTo(AiQualityItem.STATUS_ACTIVE);
    }
}
