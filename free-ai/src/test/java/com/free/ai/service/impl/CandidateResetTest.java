package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.ai.client.eval.EvalRemoteClient;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 手动解除候选的题库绑定（人自救）。
 * <p>
 * <b>为什么需要这个接口</b>：解绑靠 free-eval 删题后回调 free-ai，
 * 而回调是旁路 —— token 未配或服务临时不可用时它会失败。那时那个页面就**永久锁死**：
 * 想重新登记会被「已是一道题」挡住，而题库里其实已经没有那道题，前端没有任何绕过手段。
 * <p>
 * 但这个接口有个陷阱：只看候选上的 {@code caseId} 非空就解除，
 * 会在**题还在**的时候允许再收一次 —— 同一页面出现两道题，正是上一轮刚修掉的问题。
 * 所以它必须先去题库确认那道题真的不在了。
 */
class CandidateResetTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PAGE = "2128290987250438146";
    private static final String CASE_ID = "C-1796263925025";

    private final AiGenSampleRepository sampleRepository = mock(AiGenSampleRepository.class);
    private final AiQualityCandidateRepository candidateRepository =
            mock(AiQualityCandidateRepository.class);
    private final EvalRemoteClient evalRemoteClient = mock(EvalRemoteClient.class);

    private final Map<String, AiQualityCandidate> candidates = new LinkedHashMap<>();
    private final Map<String, AiGenSample> samples = new LinkedHashMap<>();

    private CandidateServiceImpl service() {
        when(candidateRepository.findById(anyString())).thenAnswer(inv ->
                Optional.ofNullable(candidates.get(inv.getArgument(0))));
        when(candidateRepository.findByPageIdOrderByCreatedAtDesc(anyString()))
                .thenAnswer(inv -> candidates.values().stream()
                        .filter(c -> inv.getArgument(0).equals(c.getPageId())).toList());
        when(candidateRepository.findByPageIdAndStatus(anyString(), anyString()))
                .thenAnswer(inv -> candidates.values().stream()
                        .filter(c -> inv.getArgument(0).equals(c.getPageId()))
                        .filter(c -> inv.getArgument(1).equals(c.getStatus())).toList());
        when(candidateRepository.findBySampleId(anyString())).thenAnswer(inv ->
                candidates.values().stream()
                        .filter(c -> inv.getArgument(0).equals(c.getSampleId())).toList());
        when(candidateRepository.save(any(AiQualityCandidate.class))).thenAnswer(inv -> {
            AiQualityCandidate c = inv.getArgument(0);
            candidates.put(c.getId(), c);
            return c;
        });
        when(sampleRepository.findById(anyString())).thenAnswer(inv ->
                Optional.ofNullable(samples.get(inv.getArgument(0))));
        when(sampleRepository.save(any(AiGenSample.class))).thenAnswer(inv -> {
            AiGenSample s = inv.getArgument(0);
            samples.put(s.getId(), s);
            return s;
        });
        return new CandidateServiceImpl(sampleRepository, candidateRepository,
                evalRemoteClient, new com.free.ai.support.AiJson(), MAPPER);
    }

    /** 造一条「已进题库」的候选 + 失联的样本 */
    private AiQualityCandidate accepted() {
        AiQualityCandidate c = new AiQualityCandidate();
        c.setId("K-1");
        c.setPageId(PAGE);
        c.setSampleId("S-1");
        c.setCaseId(CASE_ID);
        c.setStatus(AiQualityCandidate.STATUS_ACCEPTED);
        c.setPrompt("做一个页面");
        c.setDerivedExpectJson("{}");
        c.setDerivedNotesJson("{}");
        candidates.put(c.getId(), c);

        AiGenSample s = new AiGenSample();
        s.setId("S-1");
        s.setPageId(PAGE);
        s.setStatus(AiGenSample.STATUS_ACCEPTED);
        samples.put(s.getId(), s);
        return c;
    }

    /** ★ 题已不在题库 → 可以解除，页面重新可登记 */
    @Test
    void resetsWhenCaseIsGone() {
        accepted();
        when(evalRemoteClient.caseExists(CASE_ID)).thenReturn(Boolean.FALSE);

        Map<String, Object> result = service().reset("K-1", "admin");

        assertThat(result.get("reset")).isEqualTo(true);
        assertThat(result.get("previousCaseId")).isEqualTo(CASE_ID);
        AiQualityCandidate after = candidates.get("K-1");
        assertThat(after.getStatus()).isEqualTo(AiQualityCandidate.STATUS_CANDIDATE);
        assertThat(after.getCaseId()).isNull();
        // 样本状态也要跟着退：否则样本列表显示"已接受"而题目已删，两处说法不一致
        assertThat(samples.get("S-1").getStatus()).isEqualTo(AiGenSample.STATUS_CANDIDATE);
    }

    /**
     * ★ 题还在题库 → **必须拒绝**。
     * <p>
     * 否则解除后这个页面能再收一道题，同一页面就会有两道 ——
     * 正是上一轮刚修掉的「一个页面最多一道题」。
     */
    @Test
    void rejectsWhenCaseStillExists() {
        accepted();
        when(evalRemoteClient.caseExists(CASE_ID)).thenReturn(Boolean.TRUE);

        assertThatThrownBy(() -> service().reset("K-1", "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("还在题库里");
        // 状态一动不动
        assertThat(candidates.get("K-1").getStatus())
                .isEqualTo(AiQualityCandidate.STATUS_ACCEPTED);
        assertThat(candidates.get("K-1").getCaseId()).isEqualTo(CASE_ID);
    }

    /**
     * ★ 题库查不到时也拒绝 —— 不能把「查不到」当成「不存在」。
     * <p>
     * 这是最容易写错的一处：把 null 当 false 会在服务不可用时
     * 悄悄允许重复登记，而事后完全查不出原因。
     */
    @Test
    void rejectsWhenLibraryUnreachable() {
        accepted();
        when(evalRemoteClient.caseExists(CASE_ID)).thenReturn(null);

        assertThatThrownBy(() -> service().reset("K-1", "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("无法确认");
        assertThat(candidates.get("K-1").getStatus())
                .isEqualTo(AiQualityCandidate.STATUS_ACCEPTED);
    }

    /** 没进过题库的候选：不是错误，也不需要动作 */
    @Test
    void noopWhenCandidateNeverAccepted() {
        AiQualityCandidate c = new AiQualityCandidate();
        c.setId("K-2");
        c.setPageId(PAGE);
        c.setStatus(AiQualityCandidate.STATUS_CANDIDATE);
        c.setDerivedExpectJson("{}");
        c.setDerivedNotesJson("{}");
        candidates.put(c.getId(), c);

        Map<String, Object> result = service().reset("K-2", "admin");

        assertThat(result.get("reset")).isEqualTo(false);
        assertThat(String.valueOf(result.get("note"))).contains("没有需要解除");
    }

    @Test
    void rejectsUnknownCandidate() {
        assertThatThrownBy(() -> service().reset("nope", "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("候选不存在");
    }

    /** 解除后，这个页面必须能重新派生（不再被 already_in_library 挡住） */
    @Test
    void afterResetSamePageCanBeDerivedAgain() {
        accepted();
        when(evalRemoteClient.caseExists(CASE_ID)).thenReturn(Boolean.FALSE);
        CandidateServiceImpl service = service();
        service.reset("K-1", "admin");

        // 重新登记会走到 deriveFromSample：此时 pageId 下已没有 accepted 候选
        AiGenSample fresh = new AiGenSample();
        fresh.setId("S-2");
        fresh.setPageId(PAGE);
        fresh.setPrompt("做一个页面");
        fresh.setPromptHash("hash-new");
        fresh.setAiFactsJson("{}");
        fresh.setFinalFactsJson("{\"types\":[\"PageContainer\"]}");
        fresh.setDiffJson("{\"typesRemoved\":[],\"typesAdded\":[],\"magnitude\":0}");
        fresh.setPairingOk(true);
        samples.put(fresh.getId(), fresh);
        when(sampleRepository.findById("S-2")).thenReturn(Optional.of(fresh));

        Map<String, Object> result = service.deriveFromSample("S-2");

        assertThat(result).isNotNull();
        // 复用同一条候选（按 pageId 判重），且不再是 blocked
        assertThat(result.get("blocked")).isNull();
        assertThat(candidates).hasSize(1);
    }
}
