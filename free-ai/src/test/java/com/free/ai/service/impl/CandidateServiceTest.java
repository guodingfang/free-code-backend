package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.ai.client.eval.EvalRemoteClient;
import com.free.ai.model.document.AiGenSample;
import com.free.ai.model.document.AiQualityCandidate;
import com.free.ai.repository.AiGenSampleRepository;
import com.free.ai.repository.AiQualityCandidateRepository;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 候选题：从样本派生 → 人确认 → 进题库。
 * <p>
 * 三条被锁住的纪律：
 * <ol>
 *   <li>评测样本不能当考题来源（拿题库喂题库只造重复题）；</li>
 *   <li>同一需求只出一条（人反复调一个页面会产生多条样本，但那是同一道题）；</li>
 *   <li><b>没有生效题库版本时 accept 必须拒绝</b>，不静默丢弃 ——
 *       静默丢会让人以为"收了"，实际题库里什么都没有。</li>
 * </ol>
 */
class CandidateServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AiGenSampleRepository sampleRepository = mock(AiGenSampleRepository.class);
    private final AiQualityCandidateRepository candidateRepository =
            mock(AiQualityCandidateRepository.class);
    private final EvalRemoteClient evalRemoteClient = mock(EvalRemoteClient.class);
    private final AiJson aiJson = new AiJson();

    private final Map<String, AiQualityCandidate> candidates = new LinkedHashMap<>();

    private CandidateServiceImpl service() {
        when(sampleRepository.findTop1000ByCreatedAtAfterOrderByCreatedAtDesc(any()))
                .thenAnswer(inv -> samples);
        when(candidateRepository.findByPromptHash(anyString()))
                .thenAnswer(inv -> candidates.values().stream()
                        .filter(c -> inv.getArgument(0).equals(c.getPromptHash())).findFirst());
        // 判重现按 pageId（改题面措辞不该产生第二条候选），mock 要与真实仓储一致
        when(candidateRepository.findByPageIdOrderByCreatedAtDesc(anyString()))
                .thenAnswer(inv -> candidates.values().stream()
                        .filter(c -> inv.getArgument(0).equals(c.getPageId())).toList());
        when(candidateRepository.findByPageIdAndStatus(anyString(), anyString()))
                .thenAnswer(inv -> candidates.values().stream()
                        .filter(c -> inv.getArgument(0).equals(c.getPageId()))
                        .filter(c -> inv.getArgument(1).equals(c.getStatus())).toList());
        when(candidateRepository.findBySampleId(anyString()))
                .thenAnswer(inv -> candidates.values().stream()
                        .filter(c -> inv.getArgument(0).equals(c.getSampleId())).toList());
        when(candidateRepository.findById(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(candidates.get(inv.getArgument(0))));
        when(candidateRepository.findByStatusOrderByMagnitudeDesc(anyString()))
                .thenAnswer(inv -> candidates.values().stream()
                        .filter(c -> inv.getArgument(0).equals(c.getStatus())).toList());
        when(candidateRepository.findAllByOrderByCreatedAtDesc())
                .thenAnswer(inv -> new ArrayList<>(candidates.values()));
        when(candidateRepository.save(any(AiQualityCandidate.class))).thenAnswer(inv -> {
            AiQualityCandidate c = inv.getArgument(0);
            if (c.getId() == null) {
                c.setId("K-" + (candidates.size() + 1));
            }
            candidates.put(c.getId(), c);
            return c;
        });
        when(sampleRepository.save(any(AiGenSample.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(sampleRepository.findById(anyString())).thenAnswer(inv -> {
            String id = inv.getArgument(0);
            return samples.stream().filter(s -> id.equals(s.getId())).findFirst();
        });
        return new CandidateServiceImpl(sampleRepository, candidateRepository,
                evalRemoteClient, aiJson, MAPPER);
    }

    private final List<AiGenSample> samples = new ArrayList<>();

    /** AI 初稿：容器 + 表格 + 2 个 Button */
    private static final String AI_FACTS = """
            {"types": ["PageContainer", "TablePro", "Button"],
             "typeCounts": {"PageContainer": 1, "TablePro": 1, "Button": 2},
             "childPairs": [], "seriesTypes": [],
             "apiUrls": [], "dataSourceCodes": [], "dictTypes": [],
             "variableCodes": [], "declaredVariableCodes": [], "styleKeys": [],
             "columnCount": 3, "tableProColumnCount": 3, "dataComponents": 0,
             "boundDataComponents": 0, "selectWithOptions": 0,
             "selectWithOptionsLoose": 0, "dataCardCount": 0, "chartGrids": 0}
            """;

    /** 最终版：删光 Button、加 Pagination、表格 5 列 */
    private static final String FINAL_FACTS = """
            {"types": ["PageContainer", "TablePro", "Pagination"],
             "typeCounts": {"PageContainer": 1, "TablePro": 1, "Pagination": 1},
             "childPairs": [], "seriesTypes": [],
             "apiUrls": [], "dataSourceCodes": [], "dictTypes": [],
             "variableCodes": [], "declaredVariableCodes": [], "styleKeys": [],
             "columnCount": 5, "tableProColumnCount": 5, "dataComponents": 0,
             "boundDataComponents": 0, "selectWithOptions": 0,
             "selectWithOptionsLoose": 0, "dataCardCount": 0, "chartGrids": 0}
            """;

    private static final String DIFF = """
            {"typesRemoved": ["Button"], "typesAdded": ["Pagination"],
             "seriesRemoved": [], "seriesAdded": [],
             "apisRemoved": [], "apisAdded": [], "dictsRemoved": [], "dictsAdded": [],
             "varsRemoved": [], "varsAdded": [],
             "dataSourcesRemoved": [], "dataSourcesAdded": [],
             "childPairsRemoved": [], "childPairsAdded": [],
             "columnDelta": 2, "dataCardDelta": 0, "chartGridDelta": 0,
             "magnitude": 2,
             "summary": "人删掉了 Button；人补上了 Pagination"}
            """;

    private AiGenSample sample(String id, String hash, String source,
                               String aiFacts, String finalFacts, String diff, int magnitude) {
        AiGenSample s = new AiGenSample();
        s.setId(id);
        // 同一页面最多一道题的判重依赖 pageId
        s.setPageId("page-" + id);
        s.setPromptHash(hash);
        s.setPrompt("做一个持仓明细页，按交易单元和日期查询 #" + id);
        s.setSource(source);
        s.setScene("page_generate");
        s.setAiFactsJson(aiFacts);
        s.setFinalFactsJson(finalFacts);
        s.setDiffJson(diff);
        s.setMagnitude(magnitude);
        s.setDiffSummary("人删掉了 Button");
        s.setStatus(AiGenSample.STATUS_OBSERVED);
        samples.add(s);
        return s;
    }

    // ------------------------------------------------------------------ 生成

    @Test
    void generatesCandidateWithForbiddenFromDiff() {
        sample("S1", "h1", AiGenSample.SOURCE_USER, AI_FACTS, FINAL_FACTS, DIFF, 2);
        Map<String, Object> result = service().generate(30, 20, false);

        assertThat(result.get("created")).isEqualTo(1);
        AiQualityCandidate candidate = candidates.values().iterator().next();
        assertThat(candidate.getDerivedExpectJson()).contains("forbiddenTypes").contains("Button");
        assertThat(candidate.getDiffSummary()).contains("人删掉了 Button");
        assertThat(candidate.getMagnitude()).isEqualTo(2);
        // 页面上要能对比"AI 给了什么 vs 人最终要什么"
        assertThat(candidate.getAiTypesJson()).contains("Button");
        assertThat(candidate.getFinalTypesJson()).contains("Pagination");
    }

    /** 评测样本不能当考题来源 —— 那是拿题库喂题库 */
    @Test
    void skipsEvalSamples() {
        sample("S1", "h1", AiGenSample.SOURCE_EVAL, AI_FACTS, FINAL_FACTS, DIFF, 2);
        Map<String, Object> result = service().generate(30, 20, false);
        assertThat(result.get("created")).isEqualTo(0);
        assertThat(result.get("skippedEval")).isEqualTo(1);
        assertThat(candidates).isEmpty();
    }

    /** 同一需求只出一条，取改动最多的那条样本 */
    @Test
    void dedupesByPromptAndKeepsLargestMagnitude() {
        AiGenSample small = sample("S1", "h1", AiGenSample.SOURCE_USER,
                AI_FACTS, FINAL_FACTS, DIFF, 2);
        AiGenSample big = sample("S2", "h1", AiGenSample.SOURCE_USER,
                AI_FACTS, FINAL_FACTS, DIFF, 9);

        Map<String, Object> result = service().generate(30, 20, false);

        assertThat(result.get("created")).isEqualTo(1);
        assertThat(candidates).hasSize(1);
        // 保留改动大的那条
        assertThat(candidates.values().iterator().next().getSampleId()).isEqualTo("S2");
        assertThat(candidates.values().iterator().next().getMagnitude()).isEqualTo(9);
    }

    /** 已有候选的需求跳过（被拒过的也不该反复冒出来） */
    @Test
    void skipsExistingCandidate() {
        sample("S1", "h1", AiGenSample.SOURCE_USER, AI_FACTS, FINAL_FACTS, DIFF, 2);
        CandidateServiceImpl service = service();
        service.generate(30, 20, false);
        assertThat(candidates).hasSize(1);

        Map<String, Object> second = service.generate(30, 20, false);
        assertThat(second.get("created")).isEqualTo(0);
        assertThat(second.get("skippedDuplicate")).isEqualTo(1);
        assertThat(candidates).hasSize(1);
    }

    /** 只取人真的改过的那条（requireEdited） */
    @Test
    void requireEditedFiltersUnchangedSamples() {
        sample("S1", "h1", AiGenSample.SOURCE_USER, AI_FACTS, FINAL_FACTS, DIFF, 2);
        sample("S2", "h2", AiGenSample.SOURCE_USER, AI_FACTS, FINAL_FACTS, DIFF, 0);

        Map<String, Object> result = service().generate(30, 20, true);
        assertThat(result.get("created")).isEqualTo(1);
        assertThat(candidates.values().iterator().next().getPromptHash()).isEqualTo("h1");
    }

    @Test
    void skipsSamplesWithoutPrompt() {
        AiGenSample noPrompt = sample("S1", "h1", AiGenSample.SOURCE_USER,
                AI_FACTS, FINAL_FACTS, DIFF, 2);
        noPrompt.setPrompt(null);
        Map<String, Object> result = service().generate(30, 20, false);
        assertThat(result.get("skippedNoPrompt")).isEqualTo(1);
        assertThat(candidates).isEmpty();
    }

    // ------------------------------------------------------------------ 审核

    /** ★ 没有生效题库版本时 accept 必须拒绝，不能静默丢弃 */
    @Test
    void acceptFailsWhenNoActiveCaseSet() {
        sample("S1", "h1", AiGenSample.SOURCE_USER, AI_FACTS, FINAL_FACTS, DIFF, 2);
        CandidateServiceImpl service = service();
        service.generate(30, 20, false);
        String id = candidates.keySet().iterator().next();

        when(evalRemoteClient.activeCaseSetVersion()).thenReturn(null);

        assertThatThrownBy(() -> service.accept(id, null, "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("没有生效题库版本");
        // 候选保持未处理，可重试
        assertThat(candidates.get(id).getStatus())
                .isEqualTo(AiQualityCandidate.STATUS_CANDIDATE);
    }

    /** accept 成功后候选与样本都标 accepted */
    @Test
    void acceptPushesToCaseSetAndMarksBoth() throws Exception {
        AiGenSample source = sample("S1", "h1", AiGenSample.SOURCE_USER,
                AI_FACTS, FINAL_FACTS, DIFF, 2);
        CandidateServiceImpl service = service();
        service.generate(30, 20, false);
        String id = candidates.keySet().iterator().next();

        when(evalRemoteClient.activeCaseSetVersion()).thenReturn("v1");
        when(evalRemoteClient.saveCase(anyString(), any()))
                .thenReturn(MAPPER.readTree("{\"id\": \"C-1\"}"));

        Map<String, Object> result = service.accept(id, null, "admin");

        assertThat(result.get("caseId")).isEqualTo("C-1");
        assertThat(candidates.get(id).getStatus()).isEqualTo(AiQualityCandidate.STATUS_ACCEPTED);
        assertThat(source.getStatus()).isEqualTo(AiGenSample.STATUS_ACCEPTED);
    }

    /** 人可以在 accept 时删掉不认可的断言（derive 只是初稿） */
    @Test
    @SuppressWarnings("unchecked")
    void acceptAppliesRemoveKeysOverride() {
        sample("S1", "h1", AiGenSample.SOURCE_USER, AI_FACTS, FINAL_FACTS, DIFF, 2);
        CandidateServiceImpl service = service();
        service.generate(30, 20, false);
        String id = candidates.keySet().iterator().next();

        when(evalRemoteClient.activeCaseSetVersion()).thenReturn("v1");
        final Map<String, Object> captured = new LinkedHashMap<>();
        when(evalRemoteClient.saveCase(anyString(), any())).thenAnswer(inv -> {
            captured.putAll((Map<String, Object>) inv.getArgument(1));
            return MAPPER.readTree("{\"id\": \"C-1\"}");
        });

        service.accept(id, Map.of("removeKeys", List.of("minTableColumns")), "admin");

        String expect = String.valueOf(captured.get("expect"));
        assertThat(expect).contains("forbiddenTypes").doesNotContain("minTableColumns");
    }

    /** 写题库失败时不能把候选标成 accepted —— 否则人以为收了，题库里什么都没有 */
    @Test
    void acceptKeepsCandidateWhenSaveFails() {
        sample("S1", "h1", AiGenSample.SOURCE_USER, AI_FACTS, FINAL_FACTS, DIFF, 2);
        CandidateServiceImpl service = service();
        service.generate(30, 20, false);
        String id = candidates.keySet().iterator().next();

        when(evalRemoteClient.activeCaseSetVersion()).thenReturn("v1");
        when(evalRemoteClient.saveCase(anyString(), any())).thenReturn(null);

        assertThatThrownBy(() -> service.accept(id, null, "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("写进题库失败");
        assertThat(candidates.get(id).getStatus())
                .isEqualTo(AiQualityCandidate.STATUS_CANDIDATE);
    }

    @Test
    void rejectRecordsReason() {
        sample("S1", "h1", AiGenSample.SOURCE_USER, AI_FACTS, FINAL_FACTS, DIFF, 2);
        CandidateServiceImpl service = service();
        service.generate(30, 20, false);
        String id = candidates.keySet().iterator().next();

        Map<String, Object> result = service.reject(id, "这个需求太特殊", "admin");
        assertThat(result.get("status")).isEqualTo(AiQualityCandidate.STATUS_REJECTED);
        assertThat(candidates.get(id).getRejectReason()).isEqualTo("这个需求太特殊");
    }

    @Test
    void cannotDecideTwice() {
        sample("S1", "h1", AiGenSample.SOURCE_USER, AI_FACTS, FINAL_FACTS, DIFF, 2);
        CandidateServiceImpl service = service();
        service.generate(30, 20, false);
        String id = candidates.keySet().iterator().next();
        service.reject(id, "x", "admin");

        assertThatThrownBy(() -> service.reject(id, "y", "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("已处理");
    }

    // ---------------------------------------------------------------- 规则改进后重新派生

    /**
     * ★ 已存在的未审候选，要按**当前规则**重新派生，而不是原样返回。
     * <p>
     * 实测踩到：修好「人删了指标卡 → 派生 maxDataCards」之后重新登记，
     * 候选里依然没有这个键 —— 因为这里直接返回了旧对象。
     * 后果是规则改进了，人重新登记一次看到的还是旧断言，而且没有任何提示。
     */
    @Test
    void reDerivesExistingPendingCandidate() {
        sample("S1", "h1", AiGenSample.SOURCE_USER, AI_FACTS, FINAL_FACTS, DIFF, 2);
        CandidateServiceImpl service = service();
        service.generate(30, 20, false);
        AiQualityCandidate candidate = candidates.values().iterator().next();
        String originalId = candidate.getId();
        // 模拟"这条候选是旧规则派生的"：把派生字段清空
        candidate.setDerivedExpectJson("{}");
        candidate.setDerivedNotesJson("{}");
        candidateRepository.save(candidate);

        service.deriveFromSample("S1");

        AiQualityCandidate refreshed = candidates.get(originalId);
        assertThat(refreshed).as("不该新建候选").isNotNull();
        assertThat(candidates).as("不该堆出第二条").hasSize(1);
        assertThat(refreshed.getDerivedExpectJson())
                .as("必须用当前规则重新派生")
                .contains("forbiddenTypes")
                .contains("Button");
        assertThat(refreshed.getId()).isEqualTo(originalId);
    }

    /** 已接受 / 已拒绝的候选不能被重新派生改写 —— 那是人做过的决定 */
    @Test
    void doesNotOverwriteDecidedCandidate() {
        sample("S1", "h1", AiGenSample.SOURCE_USER, AI_FACTS, FINAL_FACTS, DIFF, 2);
        CandidateServiceImpl service = service();
        service.generate(30, 20, false);
        AiQualityCandidate candidate = candidates.values().iterator().next();
        candidate.setStatus(AiQualityCandidate.STATUS_ACCEPTED);
        candidate.setCaseId("C-1");
        String frozen = candidate.getDerivedExpectJson();

        service.deriveFromSample("S1");

        assertThat(candidates.get(candidate.getId()).getStatus())
                .isEqualTo(AiQualityCandidate.STATUS_ACCEPTED);
        assertThat(candidates.get(candidate.getId()).getDerivedExpectJson())
                .as("已决定的候选内容不该被机器改写").isEqualTo(frozen);
        assertThat(candidates.get(candidate.getId()).getCaseId()).isEqualTo("C-1");
    }
}