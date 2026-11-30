package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.ai.client.eval.EvalRemoteClient;
import com.free.ai.client.knowledge.ComponentContractProvider;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenLesson;
import com.free.ai.model.document.AiGenMetric;
import com.free.ai.repository.AiGenLessonRepository;
import com.free.ai.repository.AiGenMetricRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 规则挖取。
 * <p>
 * 三条必须锁住的边界，每一条都对应一次"不锁就会静默出错"：
 * <ol>
 *   <li>契约查不到就<b>不生成</b>规则（瞎猜的规则会跟随每一次生成）；</li>
 *   <li>只有证据够且可机器判定时才<b>自动启用</b>；</li>
 *   <li>重复挖到同一条只刷新证据，<b>不重置人的裁决</b>。</li>
 * </ol>
 */
class LessonMinerTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final AiGenLessonRepository lessonRepository = mock(AiGenLessonRepository.class);
    private final AiGenMetricRepository metricRepository = mock(AiGenMetricRepository.class);
    private final ComponentContractProvider contractProvider = mock(ComponentContractProvider.class);
    private final EvalRemoteClient evalRemoteClient = mock(EvalRemoteClient.class);
    private final AiProperties properties = new AiProperties();

    private LessonMinerServiceImpl miner() {
        return new LessonMinerServiceImpl(lessonRepository, metricRepository,
                contractProvider, evalRemoteClient, properties);
    }

    private void givenContract(String type, String propsJson) throws Exception {
        JsonNode props = mapper.readTree(propsJson);
        when(contractProvider.get(type)).thenReturn(
                new ComponentContractProvider.ComponentContract(props, null, null, null, true));
    }

    private void givenMissingContract(String type) {
        when(contractProvider.get(type)).thenReturn(ComponentContractProvider.ComponentContract.missing());
    }

    private AiGenMetric metric(String source, String signature, LocalDateTime at) {
        AiGenMetric row = new AiGenMetric();
        row.setSource(source);
        row.setScene("page_generate_from_plan");
        row.setIssueSignatures(List.of(signature));
        row.setCreatedAt(at);
        return row;
    }

    private void givenMetrics(AiGenMetric... rows) {
        when(metricRepository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(any()))
                .thenReturn(List.of(rows));
    }

    private void captureSaved(List<AiGenLesson> sink) {
        when(lessonRepository.save(any(AiGenLesson.class))).thenAnswer(inv -> {
            AiGenLesson lesson = inv.getArgument(0);
            sink.add(lesson);
            return lesson;
        });
    }

    @Test
    void skipsWhenContractCannotResolveExpectedType() {
        givenMissingContract("ChartPro");
        givenMetrics(metric(AiGenMetric.SOURCE_USER, "PROP_TYPE|ChartPro|config.props.grids",
                LocalDateTime.now()));
        List<AiGenLesson> saved = new ArrayList<>();
        captureSaved(saved);

        Map<String, Object> result = miner().mine(7);

        assertThat(saved).isEmpty();
        assertThat(result.get("created")).isEqualTo(0);
        assertThat(result.get("skipped")).isEqualTo(1);
    }

    @Test
    void createsDraftWithExactTypeFromContract() throws Exception {
        givenContract("ChartPro", "{\"grids\": {\"type\": \"array\"}}");
        givenMetrics(metric(AiGenMetric.SOURCE_USER, "PROP_TYPE|ChartPro|config.props.grids",
                LocalDateTime.now()));
        List<AiGenLesson> saved = new ArrayList<>();
        captureSaved(saved);

        Map<String, Object> result = miner().mine(7);

        assertThat(saved).hasSize(1);
        AiGenLesson lesson = saved.get(0);
        assertThat(lesson.getText()).isEqualTo("ChartPro 的 grids 必须是 array。");
        assertThat(lesson.getStatus()).isEqualTo(AiGenLesson.STATUS_DRAFT);
        assertThat(lesson.getTier()).isEqualTo(AiGenLesson.TIER_MECHANICAL);
        assertThat(lesson.getDedupKey()).isEqualTo("metric:PROP_TYPE|ChartPro|config.props.grids");
        assertThat(lesson.getAppliesTo()).contains("page_generate_from_plan");
        assertThat(result.get("created")).isEqualTo(1);
    }

    /** 证据够了才自动启用：一条样本就上线等于把生产行为交给运气 */
    @Test
    void doesNotAutoActivateWithinOneDay() throws Exception {
        givenContract("ChartPro", "{\"grids\": {\"type\": \"array\"}}");
        LocalDateTime today = LocalDateTime.now();
        givenMetrics(
                metric(AiGenMetric.SOURCE_USER, "PROP_TYPE|ChartPro|config.props.grids", today),
                metric(AiGenMetric.SOURCE_USER, "PROP_TYPE|ChartPro|config.props.grids", today),
                metric(AiGenMetric.SOURCE_USER, "PROP_TYPE|ChartPro|config.props.grids", today),
                metric(AiGenMetric.SOURCE_USER, "PROP_TYPE|ChartPro|config.props.grids", today),
                metric(AiGenMetric.SOURCE_USER, "PROP_TYPE|ChartPro|config.props.grids", today));
        List<AiGenLesson> saved = new ArrayList<>();
        captureSaved(saved);

        miner().mine(7);

        // 5 条证据但只跨 1 天 → 仍不自动启用
        assertThat(saved.get(0).getStatus()).isEqualTo(AiGenLesson.STATUS_DRAFT);
    }

    @Test
    void autoActivatesAcrossTwoDays() throws Exception {
        givenContract("ChartPro", "{\"grids\": {\"type\": \"array\"}}");
        LocalDateTime day1 = LocalDateTime.now().minusDays(1);
        LocalDateTime day2 = LocalDateTime.now();
        givenMetrics(
                metric(AiGenMetric.SOURCE_USER, "PROP_TYPE|ChartPro|config.props.grids", day1),
                metric(AiGenMetric.SOURCE_USER, "PROP_TYPE|ChartPro|config.props.grids", day1),
                metric(AiGenMetric.SOURCE_USER, "PROP_TYPE|ChartPro|config.props.grids", day1),
                metric(AiGenMetric.SOURCE_USER, "PROP_TYPE|ChartPro|config.props.grids", day2),
                metric(AiGenMetric.SOURCE_USER, "PROP_TYPE|ChartPro|config.props.grids", day2));
        List<AiGenLesson> saved = new ArrayList<>();
        captureSaved(saved);

        miner().mine(7);

        assertThat(saved.get(0).getStatus()).isEqualTo(AiGenLesson.STATUS_ACTIVE);
        assertThat(saved.get(0).getDecidedBy()).isEqualTo("auto");
    }

    /** 评测流量不能进挖取：它跑的是固定题库，学出来的是"评测环境专属"规则 */
    @Test
    void ignoresEvalSourcedMetrics() throws Exception {
        givenContract("ChartPro", "{\"grids\": {\"type\": \"array\"}}");
        givenMetrics(metric(AiGenMetric.SOURCE_EVAL, "PROP_TYPE|ChartPro|config.props.grids",
                LocalDateTime.now()));
        List<AiGenLesson> saved = new ArrayList<>();
        captureSaved(saved);

        miner().mine(7);

        assertThat(saved).isEmpty();
    }

    @Test
    void refreshesExistingWithoutResettingDecision() throws Exception {
        givenContract("ChartPro", "{\"grids\": {\"type\": \"array\"}}");
        givenMetrics(metric(AiGenMetric.SOURCE_USER, "PROP_TYPE|ChartPro|config.props.grids",
                LocalDateTime.now()));

        AiGenLesson existing = new AiGenLesson();
        existing.setId("l1");
        existing.setDedupKey("metric:PROP_TYPE|ChartPro|config.props.grids");
        existing.setStatus(AiGenLesson.STATUS_RETIRED);
        existing.setDecidedBy("admin");
        existing.setText("人工写过的正文内容。");
        when(lessonRepository.findByDedupKey("metric:PROP_TYPE|ChartPro|config.props.grids"))
                .thenReturn(Optional.of(existing));
        List<AiGenLesson> saved = new ArrayList<>();
        captureSaved(saved);

        Map<String, Object> result = miner().mine(7);

        assertThat(result.get("refreshed")).isEqualTo(1);
        assertThat(existing.getStatus()).isEqualTo(AiGenLesson.STATUS_RETIRED);
        // 人改过的正文不能被模板覆盖
        assertThat(existing.getText()).isEqualTo("人工写过的正文内容。");
    }

    @Test
    void evalFailuresBecomeJudgmentDrafts() throws Exception {
        when(metricRepository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(any()))
                .thenReturn(List.of());
        JsonNode latest = mapper.readTree("{\"data\":{\"latest\":{\"runId\":\"2026-11-27-170623\"}}}");
        when(evalRemoteClient.regressionLatest()).thenReturn(latest);
        JsonNode cases = mapper.readTree("""
                [{"id": "P2-G03", "failedHardChecks": ["hasDataSource"]},
                 {"id": "P2-G05", "failedHardChecks": ["hasDataSource"]}]
                """);
        when(evalRemoteClient.runCases("2026-11-27-170623")).thenReturn(cases);
        List<AiGenLesson> saved = new ArrayList<>();
        captureSaved(saved);

        miner().mine(7);

        assertThat(saved).hasSize(1);
        AiGenLesson lesson = saved.get(0);
        assertThat(lesson.getTier()).isEqualTo(AiGenLesson.TIER_JUDGMENT);
        assertThat(lesson.getStatus()).isEqualTo(AiGenLesson.STATUS_DRAFT);
        assertThat(lesson.getText()).contains("hasDataSource");
        assertThat(lesson.getAppliesTo()).contains("page_plan");
        assertThat(lesson.getEvidenceCount()).isEqualTo(2);
    }

    @Test
    void mapsCheckNamesToKinds() {
        assertThat(LessonMinerServiceImpl.kindOfCheck("child:Tabs>TabPanelPage"))
                .isEqualTo(AiGenLesson.KIND_CHILD_TYPE);
        assertThat(LessonMinerServiceImpl.kindOfCheck("type:TablePro"))
                .isEqualTo(AiGenLesson.KIND_REQUIREMENT);
        assertThat(LessonMinerServiceImpl.kindOfCheck("maxChartGrids"))
                .isEqualTo(AiGenLesson.KIND_REQUIREMENT);
        assertThat(LessonMinerServiceImpl.kindOfCheck("hasDataSource"))
                .isEqualTo(AiGenLesson.KIND_EVAL_CHECK);
    }

    @Test
    void shortensPropPath() {
        assertThat(LessonMinerServiceImpl.shortPropPath("config.props.grids")).isEqualTo("grids");
        assertThat(LessonMinerServiceImpl.shortPropPath("config.props.formItem.name"))
                .isEqualTo("formItem.name");
        assertThat(LessonMinerServiceImpl.shortPropPath("props.pageSize")).isEqualTo("pageSize");
        assertThat(LessonMinerServiceImpl.shortPropPath("-")).isEqualTo("props");
    }
}
