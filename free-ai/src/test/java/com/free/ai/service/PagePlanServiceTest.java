package com.free.ai.service;
import com.free.ai.service.AiImageService;
import com.free.ai.service.support.ParsedResult;
import com.free.ai.service.impl.PagePlanServiceImpl;
import com.free.ai.service.support.PagePlanResourceBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.client.chat.ChatCompletion;
import com.free.ai.client.chat.ChatProvider;
import com.free.ai.client.chat.ChatRequest;
import com.free.ai.client.chat.UpstreamErrorMapper;
import com.free.ai.client.knowledge.ComponentCatalogProvider;
import com.free.ai.client.knowledge.KnowledgeClient;
import com.free.ai.client.knowledge.MetricsClient;
import com.free.ai.client.knowledge.ReferencePageClient;
import com.free.ai.client.page.PageResourceClient;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiPageDraftDoc;
import com.free.ai.model.dto.PagePlanConfirmDTO;
import com.free.ai.model.dto.PagePlanContextDTO;
import com.free.ai.model.dto.PagePlanDTO;
import com.free.ai.model.vo.PagePlanVO;
import com.free.ai.prompt.HistoryBuilder;
import com.free.ai.repository.AiPageDraftRepository;
import com.free.ai.scene.PagePlanScene;
import com.free.ai.support.AiJson;
import com.free.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PagePlanServiceTest {

    private final AiJson aiJson = new AiJson();
    private final PagePlanScene planScene = mock(PagePlanScene.class);
    private final ChatProvider chatProvider = mock(ChatProvider.class);
    private final AiImageService aiImageService = mock(AiImageService.class);
    private final ConversationService conversationService = mock(ConversationService.class);
    private final KnowledgeClient knowledgeClient = mock(KnowledgeClient.class);
    private final ComponentCatalogProvider catalogProvider = mock(ComponentCatalogProvider.class);
    private final MetricsClient metricsClient = mock(MetricsClient.class);
    private final ReferencePageClient referencePageClient = mock(ReferencePageClient.class);
    private final PageResourceClient resourceClient = mock(PageResourceClient.class);
    private final AiPageDraftRepository draftRepository = mock(AiPageDraftRepository.class);

    private AiProperties properties;
    private PagePlanService service;

    @BeforeEach
    void setUp() {
        properties = new AiProperties();
        properties.getProvider().setApiKey("test-key");
        properties.getScenes().put("page_plan", new AiProperties.SceneOptions());

        service = new PagePlanServiceImpl(properties, planScene, chatProvider, conversationService,
                new HistoryBuilder(), knowledgeClient, catalogProvider,
                referencePageClient, draftRepository, aiJson,
                new UpstreamErrorMapper(),
                new PagePlanResourceBuilder(aiJson, properties, metricsClient, resourceClient),
                aiImageService,
                // 规划层的注入网关：默认三源皆空，本用例只关心规划本身
                new com.free.ai.semantic.AssetGateway(
                        new com.free.ai.semantic.ItemSelector(
                                org.mockito.Mockito.mock(
                                        com.free.ai.repository.AiQualityItemRepository.class),
                                properties),
                        org.mockito.Mockito.mock(com.free.ai.client.knowledge.ExemplarClient.class),
                        org.mockito.Mockito.mock(com.free.ai.service.ItemInjectionCounter.class),
                        properties));

        when(catalogProvider.fetchCatalog()).thenReturn(aiJson.read("[{\"type\":\"line-chart\"}]"));
        when(resourceClient.snapshot()).thenReturn(new PageResourceClient.ResourceSnapshot(
                true, Set.of("ds1"), true, Set.of("tradeType"),
                true, Set.of("month"), true, Set.of("101")));
        when(metricsClient.resolve(any(), any(), any(), anyInt()))
                .thenReturn(MetricsClient.ResolveResult.available(List.of()));
        when(planScene.buildMessages(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(List.of());
        when(draftRepository.save(any(AiPageDraftDoc.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void returnsPlanAndFiltersUnknownCitations() {
        stubPlan("""
                {"summary":"交易分析","confidence":"high","sections":[
                  {"title":"概览","citations":["c1","c9"]}],
                 "risks":[],"openQuestions":[],"citations":["c1","c9"]}
                """);
        when(knowledgeClient.retrieve(anyString(), any()))
                .thenReturn(retrieved(List.of(chunk("c1"), chunk("c2"))));

        PagePlanVO vo = service.plan(dto(), 9L);

        assertThat(vo.getSummary()).isEqualTo("交易分析");
        assertThat(vo.getCitations()).hasSize(1);
        assertThat(vo.getCitations().get(0).get("chunkId").asText()).isEqualTo("c1");
        assertThat(vo.getWarnings()).anyMatch(w -> w.contains("无法在检索结果中确认"));
        assertThat(vo.getMode()).isEqualTo("hybrid");
        assertThat(vo.getVectorUsed()).isTrue();
        assertThat(vo.getRound()).isEqualTo(1);
        assertThat(vo.getParentPlanId()).isNull();

        ArgumentCaptor<AiPageDraftDoc> captor = ArgumentCaptor.forClass(AiPageDraftDoc.class);
        verify(draftRepository).save(captor.capture());
        AiPageDraftDoc saved = captor.getValue();
        assertThat(saved.getStatus()).isEqualTo("draft");
        assertThat(saved.getUserId()).isEqualTo("9");
        assertThat(saved.getRound()).isEqualTo(1);
        assertThat(saved.getParentPlanId()).isNull();
        // 规划时的模块要落到草稿：生成（page/generate）靠它按模块取物料/参考页
        assertThat(saved.getModuleId()).isEqualTo("101");
        assertThat(saved.getPlanJson()).contains("\"c1\"").doesNotContain("c9");
    }

    @Test
    void rejectsPlanWithoutSections() {
        stubPlan("""
                {"summary":"空规划","confidence":"high","citations":[]}
                """);
        when(knowledgeClient.retrieve(anyString(), any())).thenReturn(retrieved(List.of()));

        assertThatThrownBy(() -> service.plan(dto(), 9L))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1200);
        verify(draftRepository, never()).save(any());
    }

    @Test
    void degradesWhenKnowledgeUnavailable() {
        stubPlan("""
                {"summary":"无引用","sections":[{"title":"概览"}],"citations":[]}
                """);
        when(knowledgeClient.retrieve(anyString(), any()))
                .thenReturn(KnowledgeClient.RetrieveResult.unavailable("知识检索不可用"));

        PagePlanVO vo = service.plan(dto(), 9L);

        assertThat(vo.getWarnings()).anyMatch(w -> w.contains("知识检索不可用"));
        assertThat(vo.getCitations()).isEmpty();
        verify(draftRepository).save(any());
    }

    @Test
    void confirmOverwritesPlanAndMarksConfirmed() {
        AiPageDraftDoc draft = draft("draft");
        when(draftRepository.findByIdAndUserId("d1", "9")).thenReturn(Optional.of(draft));
        when(draftRepository.updateStatusAndPlan(eq("d1"), eq("9"), eq("draft"),
                eq("confirmed"), anyString(), any(LocalDateTime.class))).thenReturn(1L);
        JsonNode edited = aiJson.read("{\"summary\":\"用户改过\",\"sections\":[]}");
        PagePlanConfirmDTO dto = new PagePlanConfirmDTO();
        dto.setPlanId("d1");
        dto.setPlan(edited);

        var vo = service.confirm(dto, 9L);

        assertThat(vo.getStatus()).isEqualTo("confirmed");
        ArgumentCaptor<String> planJson = ArgumentCaptor.forClass(String.class);
        verify(draftRepository).updateStatusAndPlan(eq("d1"), eq("9"), eq("draft"),
                eq("confirmed"), planJson.capture(), any(LocalDateTime.class));
        assertThat(aiJson.read(planJson.getValue()).get("summary").asText()).isEqualTo("用户改过");
    }

    @Test
    void confirmIsIdempotentButRejectsSupersededDraft() {
        AiPageDraftDoc draft = draft("draft");
        when(draftRepository.findByIdAndUserId("d1", "9")).thenReturn(Optional.of(draft));
        when(draftRepository.updateStatusAndPlan(anyString(), anyString(), anyString(),
                anyString(), anyString(), any(LocalDateTime.class))).thenReturn(0L);
        PagePlanConfirmDTO dto = new PagePlanConfirmDTO();
        dto.setPlanId("d1");
        dto.setPlan(aiJson.read("{\"sections\":[]}"));

        draft.setStatus("superseded");
        assertThatThrownBy(() -> service.confirm(dto, 9L))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1200);

        draft.setStatus("confirmed");
        assertThat(service.confirm(dto, 9L).getStatus()).isEqualTo("confirmed");
    }

    @Test
    void rejectMarksRejectedAndRejectsConfirmedDraft() {
        AiPageDraftDoc draft = draft("draft");
        when(draftRepository.findByIdAndUserId("d1", "9")).thenReturn(Optional.of(draft));
        when(draftRepository.updateStatus(eq("d1"), eq("9"), eq("draft"), eq("rejected"),
                any(LocalDateTime.class))).thenReturn(1L);

        assertThat(service.reject("d1", 9L).getStatus()).isEqualTo("rejected");

        when(draftRepository.updateStatus(eq("d1"), eq("9"), eq("draft"), eq("rejected"),
                any(LocalDateTime.class))).thenReturn(0L);
        draft.setStatus("confirmed");
        assertThatThrownBy(() -> service.reject("d1", 9L))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1200);
    }

    @Test
    void replanUsesPreviousPlanAndAnswers() {
        AiPageDraftDoc parent = draft("draft");
        parent.setRound(1);
        when(draftRepository.findByIdAndUserId("d1", "9")).thenReturn(Optional.of(parent));
        when(draftRepository.updateStatus(eq("d1"), eq("9"), eq("draft"), eq("superseded"),
                any(LocalDateTime.class))).thenReturn(1L);
        stubPlan("""
                {"summary":"交易分析 v2","confidence":"high","sections":[{"title":"概览"}],
                 "risks":[],"openQuestions":["是否支持导出"],"citations":[]}
                """);
        when(knowledgeClient.retrieve(anyString(), any())).thenReturn(retrieved(List.of()));

        PagePlanDTO dto = dto();
        dto.setMessage(null);
        dto.setPlanId("d1");
        dto.setAnswers(List.of("需要，导出 Excel", ""));
        dto.setFeedback("图表按日聚合");

        PagePlanVO vo = service.plan(dto, 9L);

        assertThat(vo.getRound()).isEqualTo(2);
        assertThat(vo.getParentPlanId()).isEqualTo("d1");

        ArgumentCaptor<PagePlanScene.ReplanContext> replanCaptor =
                ArgumentCaptor.forClass(PagePlanScene.ReplanContext.class);
        verify(planScene).buildMessages(any(), any(), any(), any(), any(), any(), replanCaptor.capture());
        PagePlanScene.ReplanContext replan = replanCaptor.getValue();
        assertThat(replan.round()).isEqualTo(2);
        assertThat(replan.parentPlanId()).isEqualTo("d1");
        assertThat(replan.answers()).hasSize(1);
        assertThat(replan.answers().get(0).question()).isEqualTo("是否需要导出功能");
        assertThat(replan.answers().get(0).answer()).isEqualTo("需要，导出 Excel");
        assertThat(replan.feedback()).isEqualTo("图表按日聚合");
        assertThat(replan.previousPlan().get("summary").asText()).isEqualTo("原规划");

        ArgumentCaptor<AiPageDraftDoc> saved = ArgumentCaptor.forClass(AiPageDraftDoc.class);
        verify(draftRepository).save(saved.capture());
        assertThat(saved.getValue().getParentPlanId()).isEqualTo("d1");
        assertThat(saved.getValue().getRound()).isEqualTo(2);
        assertThat(saved.getValue().getAnswersJson()).contains("需要，导出 Excel").doesNotContain("\"\"");
        assertThat(saved.getValue().getFeedback()).isEqualTo("图表按日聚合");
        assertThat(saved.getValue().getBasePlanJson()).contains("原规划");
        verify(draftRepository).updateStatus(eq("d1"), eq("9"), eq("draft"), eq("superseded"),
                any(LocalDateTime.class));
    }

    /** 再规划时前端通常不带 moduleId：必须继承上一版草稿的模块，否则物料/参考页会退化成全局 */
    @Test
    void replanInheritsModuleIdFromParentDraft() {
        AiPageDraftDoc parent = draft("draft");
        parent.setRound(1);
        parent.setModuleId("2112373170365976578");
        when(draftRepository.findByIdAndUserId("d1", "9")).thenReturn(Optional.of(parent));
        when(draftRepository.updateStatus(eq("d1"), eq("9"), eq("draft"), eq("superseded"),
                any(LocalDateTime.class))).thenReturn(1L);
        stubPlan("""
                {"summary":"交易分析 v2","confidence":"high","sections":[{"title":"概览"}],
                 "risks":[],"openQuestions":[],"citations":[]}
                """);
        when(knowledgeClient.retrieve(anyString(), any())).thenReturn(retrieved(List.of()));

        PagePlanDTO dto = dto();
        dto.getContext().setModuleId(null);
        dto.setMessage(null);
        dto.setPlanId("d1");
        dto.setFeedback("图表按日聚合");

        service.plan(dto, 9L);

        ArgumentCaptor<AiPageDraftDoc> saved = ArgumentCaptor.forClass(AiPageDraftDoc.class);
        verify(draftRepository).save(saved.capture());
        assertThat(saved.getValue().getModuleId()).isEqualTo("2112373170365976578");
    }

    @Test
    void replanRequiresSupplement() {
        AiPageDraftDoc parent = draft("draft");
        parent.setMessage("做一个交易分析页");
        when(draftRepository.findByIdAndUserId("d1", "9")).thenReturn(Optional.of(parent));
        PagePlanDTO dto = dto();
        dto.setMessage(null);
        dto.setPlanId("d1");

        assertThatThrownBy(() -> service.plan(dto, 9L))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1001);
        verify(draftRepository, never()).save(any());
    }

    @Test
    void replanRejectsNonDraftPlan() {
        AiPageDraftDoc parent = draft("confirmed");
        when(draftRepository.findByIdAndUserId("d1", "9")).thenReturn(Optional.of(parent));
        PagePlanDTO dto = dto();
        dto.setMessage(null);
        dto.setPlanId("d1");
        dto.setFeedback("改一下");

        assertThatThrownBy(() -> service.plan(dto, 9L))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1200);
        verify(draftRepository, never()).save(any());
    }

    @Test
    void getOwnedRejectsMissingDraft() {
        when(draftRepository.findByIdAndUserId("nope", "9")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getOwned("nope", 9L))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1100);
    }

    @Test
    void retriesWithoutPageFilterWhenPageHasNoLinkedDocuments() {
        stubPlan("""
                {"summary":"指标口径","confidence":"high","sections":[
                  {"title":"指标","citations":["c1"]}],
                 "risks":[],"openQuestions":[],"citations":["c1"]}
                """);
        when(knowledgeClient.retrieve(anyString(), any())).thenAnswer(invocation -> {
            JsonNode filters = invocation.getArgument(1);
            boolean pageFiltered = filters != null && filters.hasNonNull("pageId");
            return pageFiltered ? retrieved(List.of()) : retrieved(List.of(chunk("c1")));
        });

        PagePlanVO vo = service.plan(dto(), 9L);

        assertThat(vo.getCitations()).hasSize(1);
        assertThat(vo.getWarnings()).anyMatch(w -> w.contains("未关联知识文档"));
    }

    @Test
    void warnsWhenNoDocumentFoundEvenWithoutPageFilter() {
        stubPlan("""
                {"summary":"指标口径","confidence":"high","sections":[
                  {"title":"指标","citations":[]}],
                 "risks":[],"openQuestions":[],"citations":[]}
                """);
        when(knowledgeClient.retrieve(anyString(), any()))
                .thenReturn(retrieved(List.of()));

        PagePlanVO vo = service.plan(dto(), 9L);

        assertThat(vo.getCitations()).isEmpty();
        assertThat(vo.getWarnings()).anyMatch(w -> w.contains("未检索到相关知识文档"));
    }

    @Test
    void doesNotRetryWhenRequestHasNoPageId() {
        PagePlanDTO dto = dto();
        dto.getContext().setPageId(null);
        stubPlan("""
                {"summary":"指标口径","confidence":"high","sections":[
                  {"title":"指标","citations":[]}],
                 "risks":[],"openQuestions":[],"citations":[]}
                """);
        when(knowledgeClient.retrieve(anyString(), any()))
                .thenReturn(retrieved(List.of()));

        service.plan(dto, 9L);

        verify(knowledgeClient, times(1)).retrieve(anyString(), any());
    }

    private void stubPlan(String json) {
        when(chatProvider.complete(any(ChatRequest.class)))
                .thenReturn(ChatCompletion.builder().content(json).build());
        when(planScene.parse(anyString(), anyInt()))
                .thenReturn(ParsedResult.builder()
                        .type("full")
                        .schema(aiJson.read(json))
                        .warnings(new ArrayList<>())
                        .parseOk(true)
                        .build());
    }

    private PagePlanDTO dto() {
        PagePlanDTO dto = new PagePlanDTO();
        dto.setMessage("做一个交易分析页");
        PagePlanContextDTO context = new PagePlanContextDTO();
        context.setPageId("p1");
        context.setModuleId("101");
        dto.setContext(context);
        return dto;
    }

    private AiPageDraftDoc draft(String status) {
        AiPageDraftDoc draft = new AiPageDraftDoc();
        draft.setId("d1");
        draft.setUserId("9");
        draft.setMessage("做一个交易分析页");
        draft.setPlanJson("{\"summary\":\"原规划\",\"sections\":[],"
                + "\"openQuestions\":[\"是否需要导出功能\"]}");
        draft.setStatus(status);
        return draft;
    }

    @Test
    void enrichesCitationsWithSnippetFromRetrieval() {
        stubPlan("""
                {"summary":"指标口径","confidence":"high","sections":[
                  {"title":"指标","citations":[
                    {"chunkId":"c1","documentTitle":"营收总览-指标口径","reason":"与指标卡字段直接相关"}]}],
                 "risks":[],"openQuestions":[],"citations":[
                    {"chunkId":"c1","documentTitle":"营收总览-指标口径","reason":"与指标卡字段直接相关"}]}
                """);
        when(knowledgeClient.retrieve(anyString(), any()))
                .thenReturn(retrieved(List.of(chunk("c1"))));

        PagePlanVO vo = service.plan(dto(), 9L);

        JsonNode citation = vo.getCitations().get(0);
        assertThat(citation.get("reason").asText()).isEqualTo("与指标卡字段直接相关");
        assertThat(citation.get("snippet").asText()).isEqualTo("摘要");
        assertThat(citation.get("headingPath").asText()).isEqualTo("1. 概览");
        assertThat(citation.get("documentId").asText()).isEqualTo("doc1");
    }

    @Test
    void fallsBackToChunkTextWhenSnippetMissing() {
        stubPlan("""
                {"summary":"指标口径","confidence":"high","sections":[
                  {"title":"指标","citations":[{"chunkId":"c2","reason":"字段来源"}]}],
                 "risks":[],"openQuestions":[],"citations":[{"chunkId":"c2","reason":"字段来源"}]}
                """);
        when(knowledgeClient.retrieve(anyString(), any()))
                .thenReturn(retrieved(List.of(new KnowledgeClient.RetrievedChunk(
                        "c2", "doc2", "需求说明", 3, null, "paragraph",
                        "  多行\n正文   内容  ", null, 0.5, "internal"))));

        PagePlanVO vo = service.plan(dto(), 9L);

        JsonNode citation = vo.getCitations().get(0);
        assertThat(citation.get("snippet").asText()).isEqualTo("多行 正文 内容");
        assertThat(citation.get("documentTitle").asText()).isEqualTo("需求说明");
        assertThat(citation.get("version").asInt()).isEqualTo(3);
    }

    private KnowledgeClient.RetrieveResult retrieved(List<KnowledgeClient.RetrievedChunk> chunks) {
        return new KnowledgeClient.RetrieveResult(true, "hybrid", true, false,
                chunks, aiJson.read("[]"), null);
    }

    private KnowledgeClient.RetrievedChunk chunk(String id) {
        return new KnowledgeClient.RetrievedChunk(id, "doc1", "需求文档", 1,
                "1. 概览", "paragraph", "正文", "摘要", 0.9, "internal");
    }
}
