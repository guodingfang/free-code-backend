package com.free.ai.service;

import com.free.ai.model.document.AiGenMetric;
import com.free.ai.model.document.AiQualitySuggestion;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.repository.AiQualitySuggestionRepository;
import com.free.ai.service.impl.QualitySuggestionServiceImpl;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 建议队列与效果回写。
 * <p>
 * 这一层是闭环的最后一环：没有回写，「采纳」只是状态变更，下次看到同样失败
 * 无法判断上次改动到底有没有用。所以重点测三件事：
 * <ol>
 *   <li>**门槛**：单个桶少于 3 条不生成建议（改一条提示词要看 3 次失败才值得）；</li>
 *   <li>**去重**：已裁决过的不重复打扰，否则队列会被同样的建议刷屏；</li>
 *   <li>**裁决阈值**：改善/恶化要过 2pt 才算数 —— 零阈值会把日间波动记成"有效"，
 *       效果回写就变成一台自我表扬的机器。</li>
 * </ol>
 */
class QualitySuggestionServiceTest {

    private final AiQualitySuggestionRepository repository =
            mock(AiQualitySuggestionRepository.class);
    private final AiGenMetricRepository metricRepository = mock(AiGenMetricRepository.class);
    private final EvalGrowthService evalGrowthService = mock(EvalGrowthService.class);
    private final com.free.ai.repository.AiQualityItemRepository itemRepository =
            mock(com.free.ai.repository.AiQualityItemRepository.class);
    private final com.free.ai.semantic.ItemSelector itemSelector =
            mock(com.free.ai.semantic.ItemSelector.class);
    private final QualitySuggestionServiceImpl service = new QualitySuggestionServiceImpl(
            repository, metricRepository, evalGrowthService, itemRepository, itemSelector);

    private final Map<String, AiQualitySuggestion> store = new HashMap<>();

    private AiGenMetric failed(String bucket, int count) {
        AiGenMetric metric = new AiGenMetric();
        metric.setOutcome(AiGenMetric.OUTCOME_SUCCESS);
        metric.setSource(AiGenMetric.SOURCE_USER);
        metric.setScene("page_generate");
        metric.setCreatedAt(LocalDateTime.now());
        metric.setErrorCount(1);
        metric.setErrorCodes(switch (bucket) {
            case "structure" -> List.of("SCHEMA_SHAPE");
            case "contract" -> List.of("PROP_TYPE");
            case "resource" -> List.of("MISSING_RESOURCE");
            default -> List.of("OTHER");
        });
        metric.setErrorMessage(null);
        return metric;
    }

    private AiGenMetric timeout() {
        AiGenMetric metric = new AiGenMetric();
        metric.setOutcome(AiGenMetric.OUTCOME_TIMEOUT);
        metric.setSource(AiGenMetric.SOURCE_USER);
        metric.setScene("page_generate");
        metric.setCreatedAt(LocalDateTime.now());
        metric.setErrorMessage("1200: AI 生成超时");
        return metric;
    }

    private void givenMetrics(List<AiGenMetric> rows) {
        when(metricRepository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(any()))
                .thenReturn(rows);
    }

    private void givenNoExistingSuggestion() {
        when(repository.findByDedupKey(anyString())).thenReturn(Optional.empty());
    }

    private void captureSaves() {
        when(repository.save(any(AiQualitySuggestion.class))).thenAnswer(inv -> {
            AiQualitySuggestion item = inv.getArgument(0);
            store.put(item.getDedupKey(), item);
            return item;
        });
    }

    private void givenStructureRate(double rate) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("structureRate", rate);
        summary.put("successRate", 0.98);
        when(evalGrowthService.summary(any(Integer.class), anyString(), any(Boolean.class)))
                .thenReturn(summary);
    }

    // ------------------------------------------------------------------ 生成

    @Test
    void belowThresholdCreatesNothing() {
        givenMetrics(List.of(failed("structure", 1), failed("structure", 2)));
        givenNoExistingSuggestion();
        captureSaves();

        Map<String, Object> result = service.generate(7);

        // 结构桶只有 2 条（< 3），不生成建议
        assertThat(result.get("created")).isEqualTo(0);
        assertThat(store).isEmpty();
    }

    @Test
    void contractBucketCreatesContractFix() {
        givenMetrics(List.of(failed("contract", 1), failed("contract", 2), failed("contract", 3)));
        givenNoExistingSuggestion();
        captureSaves();
        givenStructureRate(0.94);

        service.generate(7);

        AiQualitySuggestion created = store.get("contract:contract");
        assertThat(created).isNotNull();
        assertThat(created.getType()).isEqualTo(AiQualitySuggestion.TYPE_CONTRACT_FIX);
        assertThat(created.getTargetDimension()).isEqualTo("structureRate");
        assertThat(created.getStatus()).isEqualTo(AiQualitySuggestion.STATUS_PENDING);
        assertThat(created.getVerdict()).isEqualTo(AiQualitySuggestion.VERDICT_PENDING);
        // 基线值取真实指标，不是"1 - 桶占比"的估算
        assertThat(created.getBaselineValue()).isEqualTo(0.94);
    }

    @Test
    void timeoutBucketCreatesConfigFixNotPromptFix() {
        givenMetrics(List.of(timeout(), timeout(), timeout()));
        givenNoExistingSuggestion();
        captureSaves();
        givenStructureRate(0.9);

        service.generate(7);

        AiQualitySuggestion created = store.get("timeout:timeout");
        assertThat(created).isNotNull();
        // 超时是预算问题，路由到"查配置"而不是"改提示词"
        assertThat(created.getType()).isEqualTo(AiQualitySuggestion.TYPE_CONFIG_FIX);
        assertThat(created.getTargetDimension()).isEqualTo("successRate");
    }

    /** 已有待处理建议：只刷新证据与基线，不新建（否则每跑一次评测就多一条） */
    @Test
    void existingPendingIsRefreshedNotDuplicated() {
        givenMetrics(List.of(failed("contract", 1), failed("contract", 2), failed("contract", 3)));
        givenStructureRate(0.95);
        AiQualitySuggestion existing = new AiQualitySuggestion();
        existing.setDedupKey("contract:contract");
        existing.setStatus(AiQualitySuggestion.STATUS_PENDING);
        existing.setBaselineValue(0.9);
        when(repository.findByDedupKey("contract:contract")).thenReturn(Optional.of(existing));
        captureSaves();

        Map<String, Object> result = service.generate(7);

        assertThat(result.get("created")).isEqualTo(0);
        assertThat(result.get("refreshed")).isEqualTo(1);
        assertThat(existing.getBaselineValue()).isEqualTo(0.95);
    }

    /** 已裁决（忽略/采纳）的：不再打扰，也不重置人的表态 */
    @Test
    void decidedSuggestionIsSkipped() {
        givenMetrics(List.of(failed("contract", 1), failed("contract", 2), failed("contract", 3)));
        givenStructureRate(0.95);
        AiQualitySuggestion decided = new AiQualitySuggestion();
        decided.setDedupKey("contract:contract");
        decided.setStatus(AiQualitySuggestion.STATUS_IGNORED);
        when(repository.findByDedupKey("contract:contract")).thenReturn(Optional.of(decided));

        Map<String, Object> result = service.generate(7);

        assertThat(result.get("skipped")).isEqualTo(1);
        assertThat(decided.getStatus()).isEqualTo(AiQualitySuggestion.STATUS_IGNORED);
    }

    // ------------------------------------------------------------------ 裁决

    @Test
    void acceptSchedulesEffectCheckInSevenDays() {
        AiQualitySuggestion pending = new AiQualitySuggestion();
        pending.setId("s1");
        pending.setStatus(AiQualitySuggestion.STATUS_PENDING);
        pending.setTargetDimension("structureRate");
        when(repository.findById("s1")).thenReturn(Optional.of(pending));
        when(repository.save(any(AiQualitySuggestion.class))).thenAnswer(inv -> inv.getArgument(0));
        givenStructureRate(0.9);

        Map<String, Object> result = service.decide("s1", Map.of("action", "accept"), "tester");

        assertThat(result.get("status")).isEqualTo(AiQualitySuggestion.STATUS_ACCEPTED);
        assertThat(pending.getEffectDueAt()).isAfter(LocalDateTime.now().plusDays(6));
        assertThat(pending.getVerdict()).isEqualTo(AiQualitySuggestion.VERDICT_PENDING);
        assertThat(pending.getDecidedBy()).isEqualTo("tester");
    }

    @Test
    void ignoreNeedsNoEffectCheck() {
        AiQualitySuggestion pending = new AiQualitySuggestion();
        pending.setId("s2");
        pending.setStatus(AiQualitySuggestion.STATUS_PENDING);
        when(repository.findById("s2")).thenReturn(Optional.of(pending));
        when(repository.save(any(AiQualitySuggestion.class))).thenAnswer(inv -> inv.getArgument(0));

        service.decide("s2", Map.of("action", "ignore"), "tester");

        assertThat(pending.getStatus()).isEqualTo(AiQualitySuggestion.STATUS_IGNORED);
        assertThat(pending.getEffectDueAt()).isNull();
    }

    /** 重复裁决要报错而不是静默覆盖：覆盖会让人以为"我改主意了" */
    @Test
    void cannotDecideTwice() {
        AiQualitySuggestion done = new AiQualitySuggestion();
        done.setId("s3");
        done.setStatus(AiQualitySuggestion.STATUS_ACCEPTED);
        when(repository.findById("s3")).thenReturn(Optional.of(done));

        assertThatThrownBy(() -> service.decide("s3", Map.of("action", "ignore"), "tester"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsInvalidDecideAction() {
        AiQualitySuggestion pending = new AiQualitySuggestion();
        pending.setId("s4");
        pending.setStatus(AiQualitySuggestion.STATUS_PENDING);
        when(repository.findById("s4")).thenReturn(Optional.of(pending));

        assertThatThrownBy(() -> service.decide("s4", Map.of("action", "maybe"), "tester"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------ 效果回写

    private AiQualitySuggestion dueSuggestion(String id, Double baseline) {
        AiQualitySuggestion item = new AiQualitySuggestion();
        item.setId(id);
        item.setStatus(AiQualitySuggestion.STATUS_ACCEPTED);
        item.setTargetDimension("structureRate");
        item.setBaselineValue(baseline);
        item.setVerdict(AiQualitySuggestion.VERDICT_PENDING);
        item.setEffectDueAt(LocalDateTime.now().minusDays(1));
        return item;
    }

    private void givenDue(List<AiQualitySuggestion> items) {
        when(repository.findByStatusAndEffectDueAtBefore(anyString(), any()))
                .thenReturn(items);
        when(repository.save(any(AiQualitySuggestion.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void writebackMarksEffectiveWhenImprovedBeyondThreshold() {
        AiQualitySuggestion item = dueSuggestion("d1", 0.90);
        givenDue(List.of(item));
        givenStructureRate(0.95);   // +5pt

        Map<String, Object> result = service.writebackEffects();

        assertThat(item.getVerdict()).isEqualTo(AiQualitySuggestion.VERDICT_EFFECTIVE);
        assertThat(item.getEffectValue()).isEqualTo(0.95);
        assertThat(result.get("effective")).isEqualTo(1);
    }

    /** 小于 2pt 的波动算"无效果"：留 0 阈值会把噪声记成成果 */
    @Test
    void writebackTreatsNoiseAsNoEffect() {
        AiQualitySuggestion item = dueSuggestion("d2", 0.90);
        givenDue(List.of(item));
        givenStructureRate(0.91);   // +1pt

        service.writebackEffects();

        assertThat(item.getVerdict()).isEqualTo(AiQualitySuggestion.VERDICT_NO_EFFECT);
    }

    @Test
    void writebackMarksWorseWhenDegraded() {
        AiQualitySuggestion item = dueSuggestion("d3", 0.95);
        givenDue(List.of(item));
        givenStructureRate(0.88);   // -7pt

        Map<String, Object> result = service.writebackEffects();

        assertThat(item.getVerdict()).isEqualTo(AiQualitySuggestion.VERDICT_WORSE);
        assertThat(result.get("worse")).isEqualTo(1);
    }

    /** 没有基线值无法判断，给 unknown 而不是猜"无效" */
    @Test
    void writebackYieldsUnknownWithoutBaseline() {
        AiQualitySuggestion item = dueSuggestion("d4", null);
        givenDue(List.of(item));
        givenStructureRate(0.95);

        service.writebackEffects();

        assertThat(item.getVerdict()).isEqualTo(AiQualitySuggestion.VERDICT_UNKNOWN);
    }

    @Test
    void nothingDueIsANoOp() {
        givenDue(List.of());

        Map<String, Object> result = service.writebackEffects();

        assertThat(result.get("checked")).isEqualTo(0);
        assertThat(result.get("effective")).isEqualTo(0);
    }
}
