package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.ai.client.page.PageSchemaClient;
import com.free.ai.model.document.AiGenMetric;
import com.free.ai.model.document.AiGenSample;
import com.free.ai.model.document.AiMessageDoc;
import com.free.ai.model.document.AiQualityCandidate;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.repository.AiGenSampleRepository;
import com.free.ai.repository.AiMessageRepository;
import com.free.ai.repository.AiQualityCandidateRepository;
import com.free.ai.service.CandidateService;
import com.free.ai.support.AiJson;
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
 * 「登记为考题」必须能识别出这个页面**到底有没有 AI 初稿**。
 * <p>
 * <b>这个测试是因为一次真实故障补的</b>：用户把一个 agent 生成、人工改过的页面登记成考题，
 * 界面显示「手搭页面，无 AI 初稿可比」，AI 初稿 (0)。
 * <p>
 * 根因是原实现无条件把 {@code aiFacts} 置空，注释写的是「手搭页面没有初稿」——
 * 但这个判断从来没去查过页面到底有没有生成记录。而实际上那个页面在
 * {@code ai_gen_metrics} 里有完整记录（messageId / scene / adoption 齐全）。
 * <p>
 * 后果比"少一条样本"严重得多：diff 拿不到 → {@code forbiddenTypes} 永远为空 →
 * 这道题测不出「不该有什么」，而界面上看不出任何异常。
 */
class RegisterManualDraftDetectionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PAGE_ID = "2128290987250438146";
    private static final String MESSAGE_ID = "6b10bdcf1213ed6b7b4d90ad";

    private final AiGenSampleRepository sampleRepository = mock(AiGenSampleRepository.class);
    private final AiMessageRepository messageRepository = mock(AiMessageRepository.class);
    private final AiGenMetricRepository metricRepository = mock(AiGenMetricRepository.class);
    private final AiQualityCandidateRepository candidateRepository =
            mock(AiQualityCandidateRepository.class);
    private final PageSchemaClient pageSchemaClient = mock(PageSchemaClient.class);
    private final CandidateService candidateService = mock(CandidateService.class);

    private final Map<String, AiGenSample> samples = new LinkedHashMap<>();
    private final List<AiQualityCandidate> candidates = new ArrayList<>();

    /** AI 初稿：容器 + 表格 + 2 个 Button + 分页 */
    private static final String AI_SCHEMA = """
            {"pageId": "page_test2", "elementsMap": {
              "root": {"id": "root", "type": "PageContainer"},
              "t":    {"id": "t", "type": "TablePro"},
              "b1":   {"id": "b1", "type": "Button"},
              "b2":   {"id": "b2", "type": "Button"},
              "p":    {"id": "p", "type": "Pagination"}
            }}
            """;

    /** 最终版：人删光了 Button */
    private static final String FINAL_SCHEMA = """
            {"elementsMap": {
              "root": {"id": "root", "type": "PageContainer"},
              "t":    {"id": "t", "type": "TablePro"},
              "p":    {"id": "p", "type": "Pagination"}
            }}
            """;

    private SampleCaptureServiceImpl service() {
        when(sampleRepository.findByDedupKey(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            return samples.values().stream()
                    .filter(s -> key.equals(s.getDedupKey())).findFirst();
        });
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
        org.mockito.Mockito.doAnswer(inv -> {
            samples.remove((String) inv.getArgument(0));
            return null;
        }).when(sampleRepository).deleteById(anyString());

        when(candidateRepository.findBySampleId(anyString())).thenAnswer(inv ->
                candidates.stream()
                        .filter(c -> inv.getArgument(0).equals(c.getSampleId())).toList());
        org.mockito.Mockito.doAnswer(inv -> {
            String id = inv.getArgument(0);
            candidates.removeIf(c -> id.equals(c.getId()));
            return null;
        }).when(candidateRepository).deleteById(anyString());

        when(candidateService.stats()).thenReturn(Map.of("counts", Map.of("candidate", 1)));
        when(candidateService.deriveFromSample(anyString())).thenReturn(null);

        return new SampleCaptureServiceImpl(sampleRepository, messageRepository, metricRepository,
                candidateService, candidateRepository, pageSchemaClient, new AiJson());
    }

    /** 造一条该页面的生成记录 + 对应的助手消息 */
    private void givenGenerationRecord(String adoption, String source) {
        AiGenMetric metric = new AiGenMetric();
        metric.setId("M-1");
        metric.setPageId(PAGE_ID);
        metric.setMessageId(MESSAGE_ID);
        metric.setScene("page_generate_from_plan");
        metric.setAdoption(adoption);
        metric.setSource(source);
        when(metricRepository.findByPageIdOrderByCreatedAtDesc(PAGE_ID))
                .thenReturn(List.of(metric));

        AiMessageDoc message = new AiMessageDoc();
        message.setId(MESSAGE_ID);
        message.setConversationId("conv-1");
        message.setRole("assistant");
        message.setScene("page_generate_from_plan");
        message.setContent("{\"type\":\"full\",\"schema\":" + AI_SCHEMA + "}");
        when(messageRepository.findById(MESSAGE_ID)).thenReturn(Optional.of(message));
        when(messageRepository.findByConversationIdOrderByCreatedAtAsc("conv-1"))
                .thenReturn(List.of(message));
    }

    /**
     * ★ 有生成记录时必须走成对采集，拿到 diff 与 forbiddenTypes。
     * <p>
     * 这正是用户报的那个场景：agent 生成 → 人删掉 Button → 登记为考题。
     */
    @Test
    void findsDraftWhenPageHasGenerationRecord() {
        givenGenerationRecord("edited", "user");
        when(pageSchemaClient.fetch(PAGE_ID))
                .thenReturn(readTree(FINAL_SCHEMA));

        Map<String, Object> result = service().registerManual(PAGE_ID, "做一个「测试 2」页面", null);

        assertThat(result.get("captured")).isEqualTo(true);
        assertThat(result.get("mode")).as("应识别出成对样本").isEqualTo("paired");
        assertThat(result.get("hasAiDraft")).as("必须报出有初稿").isEqualTo(true);

        AiGenSample sample = samples.values().iterator().next();
        assertThat(sample.getAiFactsJson()).as("初稿事实不能为空").isNotBlank();
        assertThat(sample.getDiffJson()).as("diff 不能为空").isNotBlank();
        // 人删掉了 Button → 这是 forbiddenTypes 的唯一来源
        assertThat(sample.getDiffJson()).contains("Button");
        assertThat(sample.getDiffSummary()).contains("人删掉了");
        assertThat(sample.getAiElementCount()).isEqualTo(5);
        assertThat(sample.getFinalElementCount()).isEqualTo(3);
    }

    /** 人填的题面优先于对话里的原话 —— 题面是人认可的表述 */
    @Test
    void humanPromptOverridesConversationPrompt() {
        givenGenerationRecord("edited", "user");
        when(pageSchemaClient.fetch(PAGE_ID)).thenReturn(readTree(FINAL_SCHEMA));

        service().registerManual(PAGE_ID, "做一个「测试 2」页面", 7L);

        AiGenSample sample = samples.values().iterator().next();
        assertThat(sample.getPrompt()).isEqualTo("做一个「测试 2」页面");
        assertThat(sample.getPromptHash()).isNotBlank();
        assertThat(sample.getModuleId()).isEqualTo(7L);
    }

    /** 没有生成记录才是真手搭：此时只能派生正向断言，要如实告知 */
    @Test
    void treatsAsManualWhenNoGenerationRecord() {
        when(metricRepository.findByPageIdOrderByCreatedAtDesc(PAGE_ID)).thenReturn(List.of());
        when(pageSchemaClient.fetch(PAGE_ID)).thenReturn(readTree(FINAL_SCHEMA));

        Map<String, Object> result = service().registerManual(PAGE_ID, "手搭一个表格页", null);

        assertThat(result.get("captured")).isEqualTo(true);
        assertThat(result.get("mode")).isEqualTo("manual");
        assertThat(result.get("hasAiDraft")).isEqualTo(false);
        AiGenSample sample = samples.values().iterator().next();
        assertThat(sample.getAiFactsJson()).isNull();
        assertThat(sample.getDiffJson()).isNull();
        assertThat(sample.getDiffSummary()).contains("手搭页面");
    }

    /**
     * 有生成记录时，要把早先那条「无初稿」的错误记录清掉。
     * <p>
     * 否则列表里同一页面会出现两条：一条永远「无初稿」，一条成对 —— 人无法判断该看哪个。
     */
    @Test
    void removesStaleManualSampleWhenDraftFound() {
        // 先造一条早先的错误记录（无初稿）
        AiGenSample stale = new AiGenSample();
        stale.setId("S-stale");
        stale.setDedupKey("manual|" + PAGE_ID);
        stale.setPageId(PAGE_ID);
        stale.setPrompt("旧题面");
        stale.setSource(AiGenSample.SOURCE_MANUAL);
        stale.setAiFactsJson(null);
        samples.put("S-stale", stale);
        // 它派生过一条还没被接受的候选
        AiQualityCandidate pending = new AiQualityCandidate();
        pending.setId("K-stale");
        pending.setSampleId("S-stale");
        pending.setStatus(AiQualityCandidate.STATUS_CANDIDATE);
        candidates.add(pending);

        givenGenerationRecord("edited", "user");
        when(pageSchemaClient.fetch(PAGE_ID)).thenReturn(readTree(FINAL_SCHEMA));

        service().registerManual(PAGE_ID, "做一个「测试 2」页面", null);

        assertThat(samples).as("旧的错误样本应被删掉").doesNotContainKey("S-stale");
        assertThat(candidates).as("基于无初稿派生的待审候选也应清掉").isEmpty();
    }

    /**
     * 已经进题库的候选不能动。
     * <p>
     * 那是人确认过的成果，重新登记不该悄悄撤掉它。
     */
    @Test
    void keepsAcceptedCandidateWhenCleaningStaleSample() {
        AiGenSample stale = new AiGenSample();
        stale.setId("S-stale");
        stale.setDedupKey("manual|" + PAGE_ID);
        stale.setPageId(PAGE_ID);
        stale.setSource(AiGenSample.SOURCE_MANUAL);
        samples.put("S-stale", stale);
        AiQualityCandidate accepted = new AiQualityCandidate();
        accepted.setId("K-accepted");
        accepted.setSampleId("S-stale");
        accepted.setStatus(AiQualityCandidate.STATUS_ACCEPTED);
        accepted.setCaseId("C-1");
        candidates.add(accepted);

        givenGenerationRecord("edited", "user");
        when(pageSchemaClient.fetch(PAGE_ID)).thenReturn(readTree(FINAL_SCHEMA));

        service().registerManual(PAGE_ID, "做一个「测试 2」页面", null);

        assertThat(candidates).as("已接受的候选要留着").hasSize(1);
        assertThat(candidates.get(0).getStatus()).isEqualTo(AiQualityCandidate.STATUS_ACCEPTED);
    }

    /** 登记后 source 一律标 manual：它表示"这条怎么进来的"，与原料来自哪无关 */
    @Test
    void marksSourceManualEvenWhenMetricIsEval() {
        givenGenerationRecord("edited", "eval");
        when(pageSchemaClient.fetch(PAGE_ID)).thenReturn(readTree(FINAL_SCHEMA));

        service().registerManual(PAGE_ID, "做一个「测试 2」页面", null);

        AiGenSample sample = samples.values().iterator().next();
        assertThat(sample.getSource()).isEqualTo(AiGenSample.SOURCE_MANUAL);
    }

    /** 页面读不到时不能崩，要给出原因 */
    @Test
    void reportsWhenPageMissing() {
        when(metricRepository.findByPageIdOrderByCreatedAtDesc(PAGE_ID)).thenReturn(List.of());
        when(pageSchemaClient.fetch(PAGE_ID)).thenReturn(null);

        Map<String, Object> result = service().registerManual(PAGE_ID, "题面", null);

        assertThat(result.get("captured")).isEqualTo(false);
        assertThat(String.valueOf(result.get("reason"))).contains("样本落库失败");
    }

    private static com.fasterxml.jackson.databind.JsonNode readTree(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
