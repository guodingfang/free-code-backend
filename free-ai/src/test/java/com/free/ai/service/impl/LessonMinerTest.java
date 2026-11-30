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

    /**
     * 评测流量里的契约类签名要能学。
     * <p>
     * 真实场景：评测一口气跑 11 条题，产生了一批真实的 {@code UNKNOWN_PROP}；
     * 如果一律只读 {@code source=user}，这些证据全被丢掉，
     * 而真实用户量又远远不够 —— 系统看起来"在学"，其实永远攒不到 5 条证据。
     * 契约类错误与环境无关（不依赖业务后端），所以吃评测流量是安全的。
     */
    @Test
    void learnsContractSignaturesFromEvalTraffic() throws Exception {
        givenContract("ChartPro", "{\"grids\": {\"type\": \"array\"}}");
        givenMetrics(
                metric(AiGenMetric.SOURCE_EVAL, "PROP_TYPE|ChartPro|config.props.grids",
                        LocalDateTime.now().minusDays(1)),
                metric(AiGenMetric.SOURCE_EVAL, "PROP_TYPE|ChartPro|config.props.grids",
                        LocalDateTime.now().minusDays(1)),
                metric(AiGenMetric.SOURCE_EVAL, "PROP_TYPE|ChartPro|config.props.grids",
                        LocalDateTime.now().minusDays(1)),
                metric(AiGenMetric.SOURCE_EVAL, "PROP_TYPE|ChartPro|config.props.grids",
                        LocalDateTime.now()),
                metric(AiGenMetric.SOURCE_EVAL, "PROP_TYPE|ChartPro|config.props.grids",
                        LocalDateTime.now()));
        List<AiGenLesson> saved = new ArrayList<>();
        captureSaved(saved);

        Map<String, Object> result = miner().mine(7);

        assertThat(result.get("created")).isEqualTo(1);
        assertThat(saved.get(0).getEvidenceCount()).isEqualTo(5);
        assertThat(saved.get(0).getStatus()).isEqualTo(AiGenLesson.STATUS_ACTIVE);
        // 证据里要能看出这是评测样本还是真实样本
        assertThat(saved.get(0).getEvidenceJson().toString()).contains("eval@");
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
        assertThat(lesson.getKind()).isEqualTo(AiGenLesson.KIND_DATA_BINDING);
        // 正文必须是「模型该怎么做」，不能是「哪条题没过」：
        // 模型不知道 P2-G03 是什么，把用例 id 拼进 prompt 等于没说
        assertThat(lesson.getText()).contains("必须绑定数据来源");
        assertThat(lesson.getText()).doesNotContain("P2-G03");
        // 用例 id 留在 evidence 里给人看
        assertThat(lesson.getEvidenceJson().toString()).contains("P2-G03");
        assertThat(lesson.getEvidenceCount()).isEqualTo(2);
    }

    /** 需求类规则必须同时投递到 plan：组件组合在 plan 就定死了 */
    @Test
    void requirementLessonsAlsoTargetPlanLayer() {
        assertThat(LessonMinerServiceImpl.appliesToForEval("type:TablePro"))
                .contains("page_plan");
        assertThat(LessonMinerServiceImpl.appliesToForEval("child:Tabs>TabPanelPage"))
                .contains("page_plan");
        // 绑定类不进 plan：规划阶段还没有元素，说了也无从下手
        assertThat(LessonMinerServiceImpl.appliesToForEval("hasDataSource"))
                .doesNotContain("page_plan");
    }

    /** 认不出的断言名也要给一句可执行的话，不能把断言名原样吐给模型 */
    @Test
    void unknownCheckGetsExecutableHint() {
        String hint = LessonMinerServiceImpl.evalHint("someFutureCheck");
        assertThat(hint).isNotBlank();
        assertThat(hint).doesNotContain("someFutureCheck");
    }

    /**
     * 存量规则即使这一轮没有新证据，派生字段也要被归正。
     * <p>
     * 真实困境：评测类规则的证据只来自**最新一次 run**。某条规则如果这次没再出现，
     * 它的 targetCodes 会永远停在旧版本（早期版本给的是空），于是效果回写永远
     * 判 unmeasurable —— 而人还在等结论。
     */
    @Test
    void refreshesDerivedFieldsWithoutNewEvidence() throws Exception {
        when(metricRepository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(any()))
                .thenReturn(List.of());
        when(evalRemoteClient.regressionLatest()).thenReturn(null);

        AiGenLesson stale = new AiGenLesson();
        stale.setId("old1");
        stale.setDedupKey("eval:hasDataSource");
        stale.setKind(AiGenLesson.KIND_EVAL_CHECK);      // 旧分类
        stale.setTier(AiGenLesson.TIER_JUDGMENT);
        stale.setAppliesTo(List.of("page_generate"));    // 旧投递层
        stale.setTargetCodes(List.of());                 // 旧版本留空
        stale.setStatus(AiGenLesson.STATUS_ACTIVE);
        stale.setText("图表必须绑定数据来源。");
        when(lessonRepository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(stale));
        when(lessonRepository.save(any(AiGenLesson.class))).thenAnswer(inv -> inv.getArgument(0));

        miner().mine(7);

        assertThat(stale.getKind()).isEqualTo(AiGenLesson.KIND_DATA_BINDING);
        assertThat(stale.getTargetCodes()).containsExactly("NO_DATA_BINDING");
        assertThat(stale.getAppliesTo()).contains("page_generate_from_plan");
        // 人工写过的正文与状态都不能被动
        assertThat(stale.getText()).isEqualTo("图表必须绑定数据来源。");
        assertThat(stale.getStatus()).isEqualTo(AiGenLesson.STATUS_ACTIVE);
    }

    /** 无线上码可映射的断言，派生时明确标不可度量并写清原因 */
    @Test
    void unmappableCheckGetsUnmeasurableNote() throws Exception {
        when(metricRepository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(any()))
                .thenReturn(List.of());
        when(evalRemoteClient.regressionLatest()).thenReturn(null);

        AiGenLesson unmappable = new AiGenLesson();
        unmappable.setId("old2");
        unmappable.setDedupKey("eval:type:TablePro");
        unmappable.setStatus(AiGenLesson.STATUS_ACTIVE);
        unmappable.setText("必须包含 TablePro。");
        when(lessonRepository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(unmappable));
        when(lessonRepository.save(any(AiGenLesson.class))).thenAnswer(inv -> inv.getArgument(0));

        miner().mine(7);

        assertThat(unmappable.getTargetCodes()).isEmpty();
        assertThat(unmappable.getEffectNote()).isNotBlank();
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
                .isEqualTo(AiGenLesson.KIND_DATA_BINDING);
        assertThat(LessonMinerServiceImpl.kindOfCheck("somethingElse"))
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
