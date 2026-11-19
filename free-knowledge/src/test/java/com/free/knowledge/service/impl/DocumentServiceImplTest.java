package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.free.knowledge.client.qdrant.QdrantClient;
import com.free.knowledge.client.system.AuditClient;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.convert.DocumentConverter;
import com.free.knowledge.mapper.RqChunkMapper;
import com.free.knowledge.mapper.RqDocumentMapper;
import com.free.knowledge.mapper.RqDocumentVersionMapper;
import com.free.knowledge.model.command.DocumentImportCommand;
import com.free.knowledge.model.document.DocumentContentDoc;
import com.free.knowledge.model.dto.DocumentReindexDTO;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.entity.RqDocumentVersion;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.ReindexResultVO;
import com.free.knowledge.repository.DocumentContentRepository;
import com.free.knowledge.service.DocumentAclService;
import com.free.knowledge.service.DocLinkService;
import com.free.knowledge.service.JobService;
import com.free.knowledge.service.MetricSuggestionService;
import com.free.knowledge.service.OriginalFileStore;
import com.free.knowledge.service.support.ChunkTypeClassifier;
import com.free.knowledge.service.support.KnowledgeConstants;
import com.free.knowledge.service.support.MarkdownChunker;
import com.free.knowledge.service.support.MarkdownParser;
import com.free.knowledge.service.support.MetricLinkSuggester;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DocumentServiceImplTest {

    private final RqDocumentMapper documentMapper = mock(RqDocumentMapper.class);
    private final RqDocumentVersionMapper versionMapper = mock(RqDocumentVersionMapper.class);
    private final RqChunkMapper chunkMapper = mock(RqChunkMapper.class);
    private final DocumentContentRepository contentRepository = mock(DocumentContentRepository.class);
    private final JobService jobService = mock(JobService.class);
    private final DocLinkService docLinkService = mock(DocLinkService.class);
    private final QdrantClient qdrantClient = mock(QdrantClient.class);
    private final MetricLinkSuggester metricLinkSuggester = mock(MetricLinkSuggester.class);
    private final MetricSuggestionService metricSuggestionService = mock(MetricSuggestionService.class);
    private final DocumentAclService documentAclService = mock(DocumentAclService.class);
    private final AuditClient auditClient = mock(AuditClient.class);
    private final OriginalFileStore originalFileStore = mock(OriginalFileStore.class);
    private final KnowledgeProperties properties = new KnowledgeProperties();
    private final ChunkTypeClassifier classifier = new ChunkTypeClassifier();
    private final MarkdownParser markdownParser = new MarkdownParser();
    private final MarkdownChunker chunker = new MarkdownChunker(properties, classifier);
    private final DocumentConverter converter = Mappers.getMapper(DocumentConverter.class);

    private final DocumentServiceImpl service = new DocumentServiceImpl(
            documentMapper, versionMapper, chunkMapper, contentRepository,
            markdownParser, chunker, classifier, properties, jobService,
            docLinkService, converter, qdrantClient, metricLinkSuggester, metricSuggestionService,
            documentAclService, auditClient, originalFileStore);
    {
        when(documentAclService.canRead(any())).thenReturn(true);
    }

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, RqDocument.class);
        TableInfoHelper.initTableInfo(assistant, RqDocumentVersion.class);
        TableInfoHelper.initTableInfo(assistant, com.free.knowledge.model.entity.RqChunk.class);
    }

    private static final String MARKDOWN = "# 需求\n\n这是正文内容，用于验证切块与入库。";

    @Test
    void newUploadWritesSourceFieldsAndParserVersion() {
        stubContentSave();

        ImportResultVO result = service.importMarkdown(command(null, KnowledgeConstants.SOURCE_UPLOAD,
                "需求.pdf", "ENG", "sha123", "pdf", "pdf-v1"), 7L, "tester");

        ArgumentCaptor<RqDocument> documentCaptor = ArgumentCaptor.forClass(RqDocument.class);
        verify(documentMapper).insert(documentCaptor.capture());
        RqDocument document = documentCaptor.getValue();
        assertThat(document.getSourceType()).isEqualTo(KnowledgeConstants.SOURCE_UPLOAD);
        assertThat(document.getSourceRef()).isEqualTo("需求.pdf");
        assertThat(document.getSourceSpace()).isEqualTo("ENG");
        assertThat(document.getSourceVersion()).isEqualTo("sha123");
        assertThat(document.getOwnerId()).isEqualTo(7L);
        assertThat(document.getCurrentVersion()).isEqualTo(1);

        ArgumentCaptor<RqDocumentVersion> versionCaptor = ArgumentCaptor.forClass(RqDocumentVersion.class);
        verify(versionMapper).insert(versionCaptor.capture());
        assertThat(versionCaptor.getValue().getParserVersion()).isEqualTo("pdf-v1");

        assertThat(result.getUnchanged()).isFalse();
        assertThat(result.getSourceType()).isEqualTo(KnowledgeConstants.SOURCE_UPLOAD);
        assertThat(result.getSourceRef()).isEqualTo("需求.pdf");
        assertThat(result.getSourceVersion()).isEqualTo("sha123");
    }

    @Test
    void sameHashReturnsUnchangedAndOnlyUpdatesTitleAndSource() {
        RqDocument document = existingDocument(10L);
        document.setSourceType(KnowledgeConstants.SOURCE_UPLOAD);
        document.setSourceRef("需求.pdf");
        document.setSourceVersion("old");
        RqDocumentVersion existing = new RqDocumentVersion();
        existing.setDocumentId(10L);
        existing.setVersion(2);
        existing.setContentHash("hash");
        when(documentMapper.selectById(10L)).thenReturn(document);
        when(versionMapper.selectOne(any())).thenReturn(existing);

        ImportResultVO result = service.importMarkdown(command(10L, KnowledgeConstants.SOURCE_UPLOAD,
                "需求.pdf", null, "new", "pdf", "pdf-v1"), 7L, "tester");

        assertThat(result.getUnchanged()).isTrue();
        assertThat(result.getVersion()).isEqualTo(2);
        assertThat(document.getSourceVersion()).isEqualTo("new");
        verify(versionMapper, never()).insert(any(RqDocumentVersion.class));
        verify(contentRepository, never()).save(any());
        verify(chunkMapper, never()).insert(any());
    }

    @Test
    void manualImportDoesNotOverwriteUploadSource() {
        RqDocument document = existingDocument(11L);
        document.setSourceType(KnowledgeConstants.SOURCE_UPLOAD);
        document.setSourceRef("需求.pdf");
        document.setSourceVersion("sha-old");
        when(documentMapper.selectById(11L)).thenReturn(document);
        when(versionMapper.selectOne(any())).thenReturn(null);
        stubContentSave();

        ImportResultVO result = service.importMarkdown(command(11L, KnowledgeConstants.SOURCE_MANUAL,
                null, null, null, "markdown", "md-v1"), 7L, "tester");

        assertThat(document.getSourceType()).isEqualTo(KnowledgeConstants.SOURCE_UPLOAD);
        assertThat(document.getSourceRef()).isEqualTo("需求.pdf");
        assertThat(document.getSourceVersion()).isEqualTo("sha-old");
        assertThat(result.getUnchanged()).isFalse();
    }

    @Test
    void recordJobFalseSkipsJobCreation() {
        stubContentSave();
        DocumentImportCommand command = new DocumentImportCommand(null, "标题", null, null, null, null,
                MARKDOWN, "markdown", "md-v1", KnowledgeConstants.SOURCE_UPLOAD,
                "a.md", null, "sha", false);

        service.importMarkdown(command, 7L, "tester");

        verify(jobService, never()).begin(anyString(), anyLong(), anyLong(), anyString(), any(), any());
    }

    @Test
    void importReactivatesArchivedDocument() {
        RqDocument document = existingDocument(13L);
        document.setStatus(KnowledgeConstants.STATUS_ARCHIVED);
        when(documentMapper.selectById(13L)).thenReturn(document);
        when(versionMapper.selectOne(any())).thenReturn(null);
        stubContentSave();

        service.importMarkdown(command(13L, KnowledgeConstants.SOURCE_CONFLUENCE,
                "123", "ENG", "6", "confluence", "confluence-v1"), 7L, "tester");

        assertThat(document.getStatus()).isEqualTo(KnowledgeConstants.STATUS_ACTIVE);
    }

    @Test
    void unchangedReimportReactivatesArchivedDocument() {
        RqDocument document = existingDocument(14L);
        document.setStatus(KnowledgeConstants.STATUS_ARCHIVED);
        RqDocumentVersion existing = new RqDocumentVersion();
        existing.setDocumentId(14L);
        existing.setVersion(2);
        existing.setContentHash("hash");
        when(documentMapper.selectById(14L)).thenReturn(document);
        when(versionMapper.selectOne(any())).thenReturn(existing);

        service.importMarkdown(command(14L, KnowledgeConstants.SOURCE_CONFLUENCE,
                "123", "ENG", "6", "confluence", "confluence-v1"), 7L, "tester");

        assertThat(document.getStatus()).isEqualTo(KnowledgeConstants.STATUS_ACTIVE);
        verify(versionMapper, never()).insert(any(RqDocumentVersion.class));
    }

    @Test
    void reindexKeepsOriginalParserVersion() {
        RqDocument document = existingDocument(12L);
        document.setCurrentVersion(2);
        when(documentMapper.selectById(12L)).thenReturn(document);

        RqDocumentVersion version = new RqDocumentVersion();
        version.setDocumentId(12L);
        version.setVersion(2);
        when(versionMapper.selectOne(any())).thenReturn(version);

        DocumentContentDoc content = new DocumentContentDoc();
        content.setDocumentId(12L);
        content.setVersion(2);
        content.setRawText(MARKDOWN);
        content.setParserVersion("pdf-v1");
        when(contentRepository.findByDocumentIdAndVersion(12L, 2)).thenReturn(Optional.of(content));
        when(jobService.begin(anyString(), anyLong(), anyLong(), anyString(), any(), any())).thenReturn(99L);

        DocumentReindexDTO dto = new DocumentReindexDTO();
        dto.setId(12L);
        ReindexResultVO result = service.reindex(dto, 7L, "tester");

        ArgumentCaptor<RqDocumentVersion> captor = ArgumentCaptor.forClass(RqDocumentVersion.class);
        verify(versionMapper).updateById(captor.capture());
        assertThat(captor.getValue().getParserVersion()).isEqualTo("pdf-v1");
        assertThat(result.getDocumentId()).isEqualTo(12L);
        verify(jobService).succeed(eq(99L), anyString(), anyLong());
    }

    @Test
    void reactivateRestoresArchivedDocumentOnlyWhenRowChanged() {
        when(documentMapper.update(isNull(), any())).thenReturn(1);
        assertThat(service.reactivate(10L)).isTrue();

        when(documentMapper.update(isNull(), any())).thenReturn(0);
        assertThat(service.reactivate(11L)).isFalse();

        assertThat(service.reactivate(null)).isFalse();
    }

    private void stubContentSave() {
        when(contentRepository.save(any())).thenAnswer(invocation -> {
            DocumentContentDoc doc = invocation.getArgument(0);
            doc.setId("content-1");
            return doc;
        });
    }

    private RqDocument existingDocument(Long id) {
        RqDocument document = new RqDocument();
        document.setId(id);
        document.setCode("DOC-" + id);
        document.setTitle("旧标题");
        document.setCurrentVersion(1);
        document.setStatus(KnowledgeConstants.STATUS_ACTIVE);
        document.setDocType("other");
        document.setSensitivity(KnowledgeConstants.SENSITIVITY_INTERNAL);
        document.setTags(List.of());
        return document;
    }

    private DocumentImportCommand command(Long documentId, String sourceType, String sourceRef,
                                          String sourceSpace, String sourceVersion,
                                          String parserId, String parserVersion) {
        return new DocumentImportCommand(documentId, "需求文档", 100L, "requirement",
                List.of("需求"), "internal", MARKDOWN, parserId, parserVersion,
                sourceType, sourceRef, sourceSpace, sourceVersion, true);
    }
}
