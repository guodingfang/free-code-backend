package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.ai.model.document.AiGenSample;
import com.free.ai.model.document.AiQualityCandidate;
import com.free.ai.repository.AiGenSampleRepository;
import com.free.ai.repository.AiQualityCandidateRepository;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 一个页面最多一道题。
 * <p>
 * <b>原来不成立</b>：候选判重只看 {@code promptHash}（题面文字），
 * 于是「同一页面 + 改一下措辞」就能生成第二条候选、再进题库一次。
 * <p>
 * 后果不是"数据难看"，而是：
 * <ul>
 *   <li>题库里同一页面出现两道题，评测时重复消耗；</li>
 *   <li>通过率被同一页面重复计入，统计失真；</li>
 *   <li>列表上看起来是"两道不同的题"，没人会发现。</li>
 * </ul>
 * <p>
 * 所以判重必须按 {@code pageId}。这个约束在这里被穷举锁住。
 */
class PageUniquenessTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PAGE = "2128290987250438146";

    private final AiGenSampleRepository sampleRepository = mock(AiGenSampleRepository.class);
    private final AiQualityCandidateRepository candidateRepository =
            mock(AiQualityCandidateRepository.class);

    private final Map<String, AiGenSample> samples = new LinkedHashMap<>();
    private final List<AiQualityCandidate> candidates = new ArrayList<>();

    private CandidateServiceImpl service() {
        when(sampleRepository.findById(anyString())).thenAnswer(inv ->
                Optional.ofNullable(samples.get(inv.getArgument(0))));
        when(sampleRepository.save(any(AiGenSample.class))).thenAnswer(inv -> {
            AiGenSample sample = inv.getArgument(0);
            if (sample.getId() == null) {
                sample.setId("S-" + (samples.size() + 1));
            }
            samples.put(sample.getId(), sample);
            return sample;
        });
        when(candidateRepository.findByPageIdOrderByCreatedAtDesc(anyString()))
                .thenAnswer(inv -> candidates.stream()
                        .filter(c -> inv.getArgument(0).equals(c.getPageId())).toList());
        when(candidateRepository.findByPageIdAndStatus(anyString(), anyString()))
                .thenAnswer(inv -> candidates.stream()
                        .filter(c -> inv.getArgument(0).equals(c.getPageId()))
                        .filter(c -> inv.getArgument(1).equals(c.getStatus())).toList());
        when(candidateRepository.findBySampleId(anyString())).thenAnswer(inv ->
                candidates.stream()
                        .filter(c -> inv.getArgument(0).equals(c.getSampleId())).toList());
        when(candidateRepository.findByPromptHash(anyString())).thenAnswer(inv ->
                candidates.stream()
                        .filter(c -> inv.getArgument(0).equals(c.getPromptHash())).findFirst());
        when(candidateRepository.save(any(AiQualityCandidate.class))).thenAnswer(inv -> {
            AiQualityCandidate c = inv.getArgument(0);
            if (c.getId() == null) {
                c.setId("K-" + (candidates.size() + 1));
            }
            candidates.removeIf(old -> c.getId().equals(old.getId()));
            candidates.add(c);
            return c;
        });
        return new CandidateServiceImpl(sampleRepository, candidateRepository,
                mock(com.free.ai.client.eval.EvalRemoteClient.class),
                new com.free.ai.support.AiJson(), MAPPER);
    }

    private static final String AI_FACTS = """
            {"types": ["PageContainer", "TablePro", "Button"],
             "typeCounts": {"PageContainer": 1, "TablePro": 1, "Button": 2},
             "childPairs": [], "seriesTypes": [], "apiUrls": [], "dataSourceCodes": [],
             "dictTypes": [], "variableCodes": [], "declaredVariableCodes": [], "styleKeys": [],
             "columnCount": 3, "tableProColumnCount": 3, "dataComponents": 0,
             "boundDataComponents": 0, "selectWithOptions": 0, "selectWithOptionsLoose": 0,
             "dataCardCount": 0, "chartGrids": 0}
            """;

    private static final String FINAL_FACTS = """
            {"types": ["PageContainer", "TablePro", "Pagination"],
             "typeCounts": {"PageContainer": 1, "TablePro": 1, "Pagination": 1},
             "childPairs": [], "seriesTypes": [], "apiUrls": [], "dataSourceCodes": [],
             "dictTypes": [], "variableCodes": [], "declaredVariableCodes": [], "styleKeys": [],
             "columnCount": 5, "tableProColumnCount": 5, "dataComponents": 0,
             "boundDataComponents": 0, "selectWithOptions": 0, "selectWithOptionsLoose": 0,
             "dataCardCount": 0, "chartGrids": 0}
            """;

    private static final String DIFF = """
            {"typesRemoved": ["Button"], "typesAdded": ["Pagination"],
             "seriesRemoved": [], "seriesAdded": [], "apisRemoved": [], "apisAdded": [],
             "dictsRemoved": [], "dictsAdded": [], "varsRemoved": [], "varsAdded": [],
             "dataSourcesRemoved": [], "dataSourcesAdded": [],
             "childPairsRemoved": [], "childPairsAdded": [],
             "columnDelta": 2, "dataCardDelta": 0, "chartGridDelta": 0,
             "magnitude": 2, "summary": "人删掉了 Button；人补上了 Pagination"}
            """;

    /** 同一页面、不同题面 → 必须复用同一条候选，不能新建 */
    private AiGenSample sample(String id, String prompt, String promptHash) {
        AiGenSample s = new AiGenSample();
        s.setId(id);
        s.setPageId(PAGE);
        s.setPrompt(prompt);
        s.setPromptHash(promptHash);
        s.setSource(AiGenSample.SOURCE_USER);
        s.setScene("page_generate");
        s.setAiFactsJson(AI_FACTS);
        s.setFinalFactsJson(FINAL_FACTS);
        s.setDiffJson(DIFF);
        s.setMagnitude(2);
        s.setDiffSummary("人删掉了 Button");
        s.setPairingOk(true);
        s.setStatus(AiGenSample.STATUS_OBSERVED);
        samples.put(id, s);
        return s;
    }

    /** ★ 改题面措辞不该产生第二条候选 */
    @Test
    void samepageDifferentWordingReusesCandidate() {
        sample("S1", "做一个「测试 2」页面", "hash-a");
        sample("S2", "做一个「测试 2」页面，要有筛选和表格", "hash-b");

        CandidateServiceImpl service = service();
        service.deriveFromSample("S1");
        service.deriveFromSample("S2");

        assertThat(candidates).as("同一页面只能有一条候选").hasSize(1);
        assertThat(candidates.get(0).getPageId()).isEqualTo(PAGE);
    }

    /** 候选必须带上 pageId —— 否则判重只能退回 promptHash（等于没修） */
    @Test
    void candidateCarriesPageId() {
        sample("S1", "做一个页面", "hash-a");
        service().deriveFromSample("S1");

        assertThat(candidates.get(0).getPageId()).isEqualTo(PAGE);
    }

    /** ★ 已进题库的页面，再次派生必须返回 blocked，且不改动候选 */
    @Test
    void acceptedCandidateBlocksFurtherDerivation() {
        sample("S1", "做一个页面", "hash-a");
        CandidateServiceImpl service = service();
        service.deriveFromSample("S1");

        AiQualityCandidate accepted = candidates.get(0);
        accepted.setStatus(AiQualityCandidate.STATUS_ACCEPTED);
        accepted.setCaseId("C-1");
        String frozen = accepted.getDerivedExpectJson();

        // 换个题面再来一次（模拟人改了措辞重新登记）
        sample("S2", "做一个页面，带分页", "hash-b");
        Map<String, Object> result = service.deriveFromSample("S2");

        assertThat(result).as("不能返回 null 让人以为成功了").isNotNull();
        assertThat(result.get("blocked")).isEqualTo("already_in_library");
        assertThat(String.valueOf(result.get("blockedReason"))).contains("已经是一道题");
        assertThat(candidates).as("不能再造一条").hasSize(1);
        assertThat(candidates.get(0).getStatus()).isEqualTo(AiQualityCandidate.STATUS_ACCEPTED);
        assertThat(candidates.get(0).getDerivedExpectJson())
                .as("已进题库的内容不该被机器改写").isEqualTo(frozen);
    }

    /** 被拒绝过的候选允许重新派生并恢复为待审（人可能改主意） */
    @Test
    void rejectedCandidateCanBeRevived() {
        sample("S1", "做一个页面", "hash-a");
        CandidateServiceImpl service = service();
        service.deriveFromSample("S1");

        AiQualityCandidate rejected = candidates.get(0);
        rejected.setStatus(AiQualityCandidate.STATUS_REJECTED);
        rejected.setRejectReason("当时觉得太特殊");
        rejected.setDerivedExpectJson("{}");

        service.deriveFromSample("S1");

        assertThat(candidates).hasSize(1);
        assertThat(candidates.get(0).getStatus())
                .isEqualTo(AiQualityCandidate.STATUS_CANDIDATE);
        assertThat(candidates.get(0).getRejectReason()).isNull();
        assertThat(candidates.get(0).getDerivedExpectJson())
                .as("恢复时要按当前规则重新派生").contains("forbiddenTypes");
    }

    /** 同一页面已有两条历史候选（旧数据的坏状态）时，不再插第三条 */
    @Test
    void doesNotAddThirdWhenHistoryAlreadyDuplicated() {
        sample("S1", "做一个页面", "hash-a");
        AiQualityCandidate old = new AiQualityCandidate();
        old.setId("K-old");
        old.setPageId(PAGE);
        old.setSampleId("S0");
        old.setStatus(AiQualityCandidate.STATUS_CANDIDATE);
        old.setPromptHash("hash-old");
        old.setDerivedExpectJson("{}");
        candidates.add(old);

        CandidateServiceImpl service = service();
        service.deriveFromSample("S1");

        assertThat(candidates).as("应复用已有的，不再新增").hasSize(1);
        assertThat(candidates.get(0).getId()).isEqualTo("K-old");
    }

    /** 没有 pageId 的历史候选也能靠 sampleId 兜住 */
    @Test
    void fallsBackToSampleIdWhenPageIdMissing() {
        sample("S1", "做一个页面", "hash-a");
        AiQualityCandidate legacy = new AiQualityCandidate();
        legacy.setId("K-legacy");
        legacy.setSampleId("S1");     // 有 sampleId，pageId 为空（旧数据）
        legacy.setStatus(AiQualityCandidate.STATUS_CANDIDATE);
        legacy.setPromptHash("hash-a");
        legacy.setDerivedExpectJson("{}");
        candidates.add(legacy);

        service().deriveFromSample("S1");

        assertThat(candidates).hasSize(1);
        assertThat(candidates.get(0).getId()).isEqualTo("K-legacy");
        assertThat(candidates.get(0).getPageId())
                .as("顺手补齐 pageId，下次判重就走快路径").isEqualTo(PAGE);
    }
}
