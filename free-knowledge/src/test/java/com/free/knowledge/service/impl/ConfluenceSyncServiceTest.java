package com.free.knowledge.service.impl;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.confluence.ConfluenceClient;
import com.free.knowledge.client.confluence.ConfluenceClient.ConfluencePage;
import com.free.knowledge.client.confluence.ConfluenceClient.ConfluencePageSummary;
import com.free.knowledge.client.confluence.ConfluenceClient.PageFetchResult;
import com.free.knowledge.client.confluence.ConfluenceClient.PageListResult;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.model.dto.ConfluenceSyncDTO;
import com.free.knowledge.model.vo.ConfluenceSyncResultVO;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.SourceDocumentRef;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.DocumentSourceService;
import com.free.knowledge.service.JobService;
import com.free.knowledge.service.support.KnowledgeConstants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConfluenceSyncServiceTest {

    private final ConfluenceClient confluenceClient = mock(ConfluenceClient.class);
    private final DocumentService documentService = mock(DocumentService.class);
    private final DocumentSourceService documentSourceService = mock(DocumentSourceService.class);
    private final JobService jobService = mock(JobService.class);
    private final KnowledgeProperties properties = new KnowledgeProperties();
    private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
    private final ConfluenceSyncServiceImpl service = new ConfluenceSyncServiceImpl(
            confluenceClient, documentService, documentSourceService, jobService, properties,
            redisTemplate);

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        when(jobService.begin(anyString(), any(), any(), any(), any(), any())).thenReturn(1L);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(anyString(), anyString(), any())).thenReturn(true);
    }

    @Test
    void skipsFetchWhenPageVersionUnchanged() {
        stubList(page(1, 5), page(2, 6));
        when(documentService.findSource(KnowledgeConstants.SOURCE_CONFLUENCE, "1"))
                .thenReturn(sourceRef(10L, "5"));
        when(documentService.findSource(KnowledgeConstants.SOURCE_CONFLUENCE, "2")).thenReturn(null);
        when(confluenceClient.fetchPage("2")).thenReturn(successPage("2"));
        when(documentSourceService.importConfluencePage(any(), any(), any(), any(), any(),
                eq(false), eq(7L), eq("tester"))).thenReturn(importResult(20L, false));

        ConfluenceSyncResultVO result = service.sync(dto(), 7L, "tester");

        assertThat(result.getScanned()).isEqualTo(2);
        assertThat(result.getUnchanged()).isEqualTo(1);
        assertThat(result.getCreated()).isEqualTo(1);
        assertThat(result.getFailed()).isZero();
        verify(confluenceClient, never()).fetchPage("1");
        verify(confluenceClient).fetchPage("2");
    }

    @Test
    void versionChangedButContentSameCountsUnchanged() {
        stubList(page(1, 5));
        when(documentService.findSource(KnowledgeConstants.SOURCE_CONFLUENCE, "1"))
                .thenReturn(sourceRef(10L, "4"));
        when(confluenceClient.fetchPage("1")).thenReturn(successPage("1"));
        when(documentSourceService.importConfluencePage(any(), any(), any(), any(), any(),
                anyBoolean(), any(), any())).thenReturn(importResult(10L, true));

        ConfluenceSyncResultVO result = service.sync(dto(), 7L, "tester");

        assertThat(result.getUnchanged()).isEqualTo(1);
        assertThat(result.getCreated()).isZero();
        assertThat(result.getUpdated()).isZero();
    }

    @Test
    void singlePageFailureContinuesAndMarksPartial() {
        stubList(page(1, 1), page(2, 1));
        when(confluenceClient.fetchPage("1"))
                .thenReturn(new PageFetchResult(false, null, 404, "Confluence 返回 404"));
        when(confluenceClient.fetchPage("2")).thenReturn(successPage("2"));
        when(documentSourceService.importConfluencePage(any(), any(), any(), any(), any(),
                anyBoolean(), any(), any())).thenReturn(importResult(20L, false));

        ConfluenceSyncResultVO result = service.sync(dto(), 7L, "tester");

        assertThat(result.getFailed()).isEqualTo(1);
        assertThat(result.getCreated()).isEqualTo(1);
        assertThat(result.getErrors()).hasSize(1);
        assertThat(result.getErrors().get(0)).contains("1:").contains("404");

        ArgumentCaptor<String> stage = ArgumentCaptor.forClass(String.class);
        verify(jobService).succeed(eq(1L), stage.capture(), anyLong());
        assertThat(stage.getValue()).isEqualTo(KnowledgeConstants.STAGE_SYNCED_PARTIAL);
    }

    @Test
    void failFastAbortsBatch() {
        stubList(page(1, 1), page(2, 1));
        when(confluenceClient.fetchPage("1"))
                .thenReturn(new PageFetchResult(false, null, 500, "Confluence 返回 500"));
        ConfluenceSyncDTO dto = dto();
        dto.setFailFast(true);

        assertThatThrownBy(() -> service.sync(dto, 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.BUSINESS_ERROR.getCode()));

        verify(confluenceClient, never()).fetchPage("2");
        verify(jobService).fail(eq(1L), eq("CONFLUENCE_SYNC_FAILED"), anyString(), anyLong());
        verify(jobService, never()).succeed(any(), anyString(), anyLong());
    }

    @Test
    void rejectsLimitOverConfiguredMax() {
        properties.getConfluence().setMaxPagesPerSync(10);
        ConfluenceSyncDTO dto = dto();
        dto.setLimit(11);

        assertThatThrownBy(() -> service.sync(dto, 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.PARAM_ERROR.getCode()));
        verify(jobService, never()).begin(anyString(), any(), any(), any(), any(), any());
        verify(confluenceClient, never()).listPages(any(), any(), anyInt(), anyInt());
    }

    @Test
    void archivesMissingPagesOnlyOnCompleteSync() {
        stubList(page(1, 5));
        when(documentService.findSource(KnowledgeConstants.SOURCE_CONFLUENCE, "1"))
                .thenReturn(sourceRef(10L, "5"));
        when(documentService.archiveDocumentsExcept(anyString(), anyString(), any()))
                .thenReturn(2);
        ConfluenceSyncDTO dto = dto();
        dto.setArchiveMissing(true);

        ConfluenceSyncResultVO result = service.sync(dto, 7L, "tester");

        assertThat(result.getArchived()).isEqualTo(2);
        verify(documentService).archiveDocumentsExcept(
                KnowledgeConstants.SOURCE_CONFLUENCE, "ENG", Set.of(10L));
    }

    @Test
    void doesNotArchiveWhenLabelFilterIsSet() {
        when(confluenceClient.listPages("ENG", "需求", 10, 0))
                .thenReturn(new PageListResult(true, List.of(page(1, 5)), false, 200, null));
        when(documentService.findSource(KnowledgeConstants.SOURCE_CONFLUENCE, "1"))
                .thenReturn(sourceRef(10L, "5"));
        ConfluenceSyncDTO dto = dto();
        dto.setLabel("需求");
        dto.setArchiveMissing(true);

        ConfluenceSyncResultVO result = service.sync(dto, 7L, "tester");

        assertThat(result.getArchived()).isZero();
        verify(documentService, never()).archiveDocumentsExcept(anyString(), anyString(), any());
    }

    @Test
    void listFailureFailsJobAndThrows() {
        when(confluenceClient.listPages("ENG", null, 10, 0))
                .thenReturn(new PageListResult(false, List.of(), false, 500, "Confluence 返回 500"));

        assertThatThrownBy(() -> service.sync(dto(), 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(ResultCode.CONFLUENCE_UPSTREAM.getCode());
                    assertThat(e.getMessage()).contains("列表拉取失败");
                });

        verify(jobService).fail(eq(1L), eq("CONFLUENCE_SYNC_FAILED"), anyString(), anyLong());
        verify(jobService, never()).succeed(any(), anyString(), anyLong());
    }

    @Test
    void startOffsetIsPassedThroughAndDisablesArchive() {
        when(confluenceClient.listPages("ENG", null, 10, 20))
                .thenReturn(new PageListResult(true, List.of(page(1, 5)), true, 200, null, 30));
        when(documentService.findSource(KnowledgeConstants.SOURCE_CONFLUENCE, "1"))
                .thenReturn(sourceRef(10L, "5"));
        ConfluenceSyncDTO dto = dto();
        dto.setStart(20);
        dto.setArchiveMissing(true);

        ConfluenceSyncResultVO result = service.sync(dto, 7L, "tester");

        assertThat(result.getTruncated()).isTrue();
        assertThat(result.getNextStart()).isEqualTo(30);
        verify(documentService, never()).archiveDocumentsExcept(anyString(), anyString(), any());
    }

    @Test
    void reactivatesArchivedPageEvenWhenVersionUnchanged() {
        stubList(page(1, 5));
        when(documentService.findSource(KnowledgeConstants.SOURCE_CONFLUENCE, "1"))
                .thenReturn(sourceRef(10L, "5", KnowledgeConstants.STATUS_ARCHIVED));

        ConfluenceSyncResultVO result = service.sync(dto(), 7L, "tester");

        assertThat(result.getUnchanged()).isEqualTo(1);
        verify(documentService).reactivate(10L);
        verify(confluenceClient, never()).fetchPage("1");
    }

    @Test
    void skipsReactivateWhenPageIsActive() {
        stubList(page(1, 5));
        when(documentService.findSource(KnowledgeConstants.SOURCE_CONFLUENCE, "1"))
                .thenReturn(sourceRef(10L, "5"));

        service.sync(dto(), 7L, "tester");

        verify(documentService, never()).reactivate(any());
    }

    @Test
    void rejectsConcurrentSyncForSameSpace() {
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(anyString(), anyString(), any())).thenReturn(false);

        assertThatThrownBy(() -> service.sync(dto(), 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.CONFLICT.getCode()));

        verify(jobService, never()).begin(anyString(), any(), any(), any(), any(), any());
        verify(confluenceClient, never()).listPages(any(), any(), anyInt(), anyInt());
    }

    private void stubList(ConfluencePageSummary... pages) {
        when(confluenceClient.listPages("ENG", null, 10, 0))
                .thenReturn(new PageListResult(true, List.of(pages), false, 200, null));
    }

    private ConfluenceSyncDTO dto() {
        ConfluenceSyncDTO dto = new ConfluenceSyncDTO();
        dto.setSpaceKey("ENG");
        dto.setLimit(10);
        dto.setModuleId(100L);
        dto.setDocType("requirement");
        return dto;
    }

    private ConfluencePageSummary page(int id, int version) {
        return new ConfluencePageSummary(String.valueOf(id), "页面" + id, "ENG", version);
    }

    private PageFetchResult successPage(String id) {
        return new PageFetchResult(true,
                new ConfluencePage(id, "页面" + id, "ENG", 9, "<p>正文</p>"), 200, null);
    }

    private SourceDocumentRef sourceRef(Long documentId, String sourceVersion) {
        return sourceRef(documentId, sourceVersion, KnowledgeConstants.STATUS_ACTIVE);
    }

    private SourceDocumentRef sourceRef(Long documentId, String sourceVersion, String status) {
        return new SourceDocumentRef(documentId, "DOC-" + documentId, "标题",
                KnowledgeConstants.SOURCE_CONFLUENCE, "1", "ENG", sourceVersion, 1, status);
    }

    private ImportResultVO importResult(Long documentId, boolean unchanged) {
        ImportResultVO vo = new ImportResultVO();
        vo.setDocumentId(documentId);
        vo.setUnchanged(unchanged);
        return vo;
    }
}
