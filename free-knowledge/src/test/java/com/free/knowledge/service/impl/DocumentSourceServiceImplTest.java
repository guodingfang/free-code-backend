package com.free.knowledge.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.confluence.ConfluenceClient;
import com.free.knowledge.client.confluence.ConfluenceClient.ConfluencePage;
import com.free.knowledge.client.confluence.ConfluenceClient.PageFetchResult;
import com.free.knowledge.client.yuque.YuqueClient;
import com.free.knowledge.client.yuque.YuqueMarkdownNormalizer;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.model.command.DocumentImportCommand;
import com.free.knowledge.model.command.OcrVersionMeta;
import com.free.knowledge.model.dto.ConfluenceImportDTO;
import com.free.knowledge.model.dto.DocumentUploadDTO;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.SourceDocumentRef;
import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.DocumentParserRegistry;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.OcrService;
import com.free.knowledge.service.OriginalFileStore;
import com.free.knowledge.service.TaskService;
import com.free.knowledge.service.support.KnowledgeConstants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DocumentSourceServiceImplTest {

    private final DocumentParserRegistry registry = mock(DocumentParserRegistry.class);
    private final DocumentService documentService = mock(DocumentService.class);
    private final ConfluenceClient confluenceClient = mock(ConfluenceClient.class);
    private final YuqueMarkdownNormalizer yuqueNormalizer = new YuqueMarkdownNormalizer();
    private final KnowledgeProperties properties = new KnowledgeProperties();
    private final OcrService ocrService = mock(OcrService.class);
    private final OriginalFileStore originalFileStore = mock(OriginalFileStore.class);
    private final TaskService taskService = mock(TaskService.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final DocumentSourceServiceImpl service = new DocumentSourceServiceImpl(
            registry, documentService, confluenceClient, yuqueNormalizer, properties,
            ocrService, originalFileStore, taskService, objectMapper);

    /** upload 现在先判格式再决定同步/异步；默认 stub 成 PDF，个别用例自行覆盖 */
    @BeforeEach
    void stubDetectedFormat() {
        when(registry.detect(any())).thenReturn(DocumentFormat.PDF);
        // 同步路径走 parse(input, parserId)：委托回单参 stub，保持各用例原有断言
        when(registry.parse(any(), any())).thenAnswer(
                invocation -> registry.parse(invocation.getArgument(0)));
    }

    @Test
    void uploadBuildsCommandWithFileNameAndShaVersion() {
        when(registry.parse(any())).thenReturn(new DocumentParseResult(
                "# 需求", DocumentFormat.PDF, "pdf", "pdf-v1", null, List.of()));
        when(documentService.importMarkdown(any(), eq(7L), eq("tester")))
                .thenReturn(new ImportResultVO());

        DocumentUploadDTO dto = new DocumentUploadDTO();
        dto.setModuleId(100L);
        dto.setDocType("requirement");
        dto.setTags(List.of("需求,指标", "验收"));
        MockMultipartFile file = new MockMultipartFile(
                "file", "需求.pdf", "application/pdf", "%PDF-1.7".getBytes(StandardCharsets.UTF_8));

        service.upload(file, dto, 7L, "tester");

        ArgumentCaptor<DocumentImportCommand> captor = ArgumentCaptor.forClass(DocumentImportCommand.class);
        verify(documentService).importMarkdown(captor.capture(), eq(7L), eq("tester"));
        DocumentImportCommand command = captor.getValue();
        assertThat(command.title()).isEqualTo("需求");
        assertThat(command.tags()).containsExactly("需求", "指标", "验收");
        assertThat(command.parserId()).isEqualTo("pdf");
        assertThat(command.parserVersion()).isEqualTo("pdf-v1");
        assertThat(command.sourceType()).isEqualTo(KnowledgeConstants.SOURCE_UPLOAD);
        assertThat(command.sourceRef()).isEqualTo("需求.pdf");
        assertThat(command.sourceVersion()).hasSize(16);
        assertThat(command.recordJob()).isTrue();
    }

    @Test
    void uploadPrefersParserTitleHint() {
        when(registry.parse(any())).thenReturn(new DocumentParseResult(
                "正文", DocumentFormat.DOCX, "docx", "docx-v1", "核心标题", List.of()));
        when(documentService.importMarkdown(any(), any(), any())).thenReturn(new ImportResultVO());
        MockMultipartFile file = new MockMultipartFile(
                "file", "a.docx", null, "PK".getBytes(StandardCharsets.UTF_8));

        service.upload(file, new DocumentUploadDTO(), 7L, "tester");

        ArgumentCaptor<DocumentImportCommand> captor = ArgumentCaptor.forClass(DocumentImportCommand.class);
        verify(documentService).importMarkdown(captor.capture(), any(), any());
        assertThat(captor.getValue().title()).isEqualTo("核心标题");
        assertThat(captor.getValue().tags()).isNull();
    }

    @Test
    void appendKeepsExistingTitleWhenTitleNotProvided() {
        when(registry.parse(any())).thenReturn(new DocumentParseResult(
                "正文", DocumentFormat.PDF, "pdf", "pdf-v1", "解析标题", List.of()));
        when(documentService.getTitle(10L)).thenReturn("原标题");
        when(documentService.importMarkdown(any(), any(), any())).thenReturn(new ImportResultVO());
        DocumentUploadDTO dto = new DocumentUploadDTO();
        dto.setDocumentId(10L);
        MockMultipartFile file = new MockMultipartFile(
                "file", "新文件.pdf", "application/pdf", "%PDF-1.7".getBytes(StandardCharsets.UTF_8));

        service.upload(file, dto, 7L, "tester");

        ArgumentCaptor<DocumentImportCommand> captor = ArgumentCaptor.forClass(DocumentImportCommand.class);
        verify(documentService).importMarkdown(captor.capture(), any(), any());
        assertThat(captor.getValue().title()).isEqualTo("原标题");
    }

    @Test
    void uploadRejectsEmptyFile() {
        MockMultipartFile file = new MockMultipartFile("file", "a.md", null, new byte[0]);

        assertThatThrownBy(() -> service.upload(file, new DocumentUploadDTO(), 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.PARAM_ERROR.getCode()));
    }

    @Test
    void uploadRejectsOversizedFile() {
        properties.getUpload().setMaxFileBytes(4);
        MockMultipartFile file = new MockMultipartFile(
                "file", "a.md", null, "12345".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.upload(file, new DocumentUploadDTO(), 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessage()).contains("超过上限"));
    }

    @Test
    void confluenceImportUsesPageMetadataAndSourceTracking() {
        when(confluenceClient.fetchPage("123")).thenReturn(new PageFetchResult(true,
                new ConfluencePage("123", "页面标题", "ENG", 5, "<p>正文</p>"), 200, null));
        when(registry.parse(any())).thenReturn(new DocumentParseResult(
                "# 页面标题\n\n正文", DocumentFormat.CONFLUENCE_STORAGE,
                "confluence", "confluence-v1", "页面标题", List.of()));
        when(documentService.findSource(KnowledgeConstants.SOURCE_CONFLUENCE, "123")).thenReturn(null);
        when(documentService.importMarkdown(any(), eq(7L), eq("tester")))
                .thenReturn(new ImportResultVO());

        ConfluenceImportDTO dto = new ConfluenceImportDTO();
        dto.setPageId("123");
        dto.setModuleId(100L);
        dto.setTags(List.of("需求"));

        service.importConfluencePage(dto, 7L, "tester");

        ArgumentCaptor<DocumentImportCommand> captor = ArgumentCaptor.forClass(DocumentImportCommand.class);
        verify(documentService).importMarkdown(captor.capture(), eq(7L), eq("tester"));
        DocumentImportCommand command = captor.getValue();
        assertThat(command.title()).isEqualTo("页面标题");
        assertThat(command.sourceType()).isEqualTo(KnowledgeConstants.SOURCE_CONFLUENCE);
        assertThat(command.sourceRef()).isEqualTo("123");
        assertThat(command.sourceSpace()).isEqualTo("ENG");
        assertThat(command.sourceVersion()).isEqualTo("5");
        assertThat(command.documentId()).isNull();
        assertThat(command.recordJob()).isTrue();
    }

    @Test
    void confluenceImportRejectsNonNumericPageId() {
        ConfluenceImportDTO dto = new ConfluenceImportDTO();
        dto.setPageId("abc");

        assertThatThrownBy(() -> service.importConfluencePage(dto, 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.PARAM_ERROR.getCode()));
        verify(documentService, never()).importMarkdown(any(), any(), any());
    }

    @Test
    void confluenceImportPropagatesFetchFailureAsBusinessError() {
        when(confluenceClient.fetchPage("404")).thenReturn(
                new PageFetchResult(false, null, 404, "Confluence 返回 404"));
        ConfluenceImportDTO dto = new ConfluenceImportDTO();
        dto.setPageId("404");

        assertThatThrownBy(() -> service.importConfluencePage(dto, 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(ResultCode.CONFLUENCE_UPSTREAM.getCode());
                    assertThat(e.getMessage()).isEqualTo("Confluence 返回 404");
                });
    }

    @Test
    void yuqueImportStripsInlineHtmlBeforeImport() {
        when(documentService.findSource(KnowledgeConstants.SOURCE_YUQUE, "290819782")).thenReturn(null);
        when(documentService.importMarkdown(any(), eq(7L), eq("tester")))
                .thenReturn(new ImportResultVO());

        YuqueClient.DocSummary doc = new YuqueClient.DocSummary("290819782", "sww3nv57yy6c9fdx",
                "261105风陵渡需求", "lake", 2831, "2026-11-18T03:54:24.000Z");
        String raw = "# 1 <font style=\"color:#000000;\">概述</font>\n\n"
                + "<font style=\"color:rgb(0,0,0);\">正文<br/>第二行</font>";

        service.importYuqueDoc(doc, "odbrqo/iy538z", raw, 100L, "requirement",
                List.of("新能源,山西"), "internal", false, 7L, "tester");

        ArgumentCaptor<DocumentImportCommand> captor = ArgumentCaptor.forClass(DocumentImportCommand.class);
        verify(documentService).importMarkdown(captor.capture(), eq(7L), eq("tester"));
        DocumentImportCommand command = captor.getValue();
        assertThat(command.title()).isEqualTo("261105风陵渡需求");
        assertThat(command.markdown()).doesNotContain("<font").doesNotContain("</font>");
        assertThat(command.markdown()).contains("# 1 概述");
        assertThat(command.markdown()).contains("正文\n第二行");
        assertThat(command.sourceType()).isEqualTo(KnowledgeConstants.SOURCE_YUQUE);
        assertThat(command.sourceRef()).isEqualTo("290819782");
        assertThat(command.sourceSpace()).isEqualTo("odbrqo/iy538z");
        assertThat(command.sourceVersion()).isEqualTo("2026-11-18T03:54:24.000Z");
        assertThat(command.parserId()).isEqualTo(YuqueMarkdownNormalizer.PARSER_ID);
        assertThat(command.parserVersion()).isEqualTo(YuqueMarkdownNormalizer.PARSER_VERSION);
        assertThat(command.tags()).containsExactly("新能源", "山西");
        assertThat(command.documentId()).isNull();
        assertThat(command.recordJob()).isFalse();
    }

    @Test
    void yuqueImportReusesExistingDocumentId() {
        when(documentService.findSource(KnowledgeConstants.SOURCE_YUQUE, "1"))
                .thenReturn(new SourceDocumentRef(555L, "DOC-555", "旧标题", "yuque",
                        "1", "odbrqo/iy538z", "v1", 3, "active"));
        when(documentService.importMarkdown(any(), any(), any())).thenReturn(new ImportResultVO());

        YuqueClient.DocSummary doc = new YuqueClient.DocSummary(
                "1", "abc", "新标题", "lake", 10, "v2");
        service.importYuqueDoc(doc, "odbrqo/iy538z", "# 正文", null, null,
                null, null, true, 7L, "tester");

        ArgumentCaptor<DocumentImportCommand> captor = ArgumentCaptor.forClass(DocumentImportCommand.class);
        verify(documentService).importMarkdown(captor.capture(), eq(7L), eq("tester"));
        assertThat(captor.getValue().documentId()).isEqualTo(555L);
        assertThat(captor.getValue().recordJob()).isTrue();
        // 命中已有文档时以 title 为准更新，documentId 走更新分支而不是新建
        assertThat(captor.getValue().title()).isEqualTo("新标题");
    }

    @Test
    void yuqueImportRejectsMissingDocId() {
        YuqueClient.DocSummary doc = new YuqueClient.DocSummary(
                "", "abc", "标题", "lake", 10, "v1");

        assertThatThrownBy(() -> service.importYuqueDoc(doc, "odbrqo/iy538z", "# 正文",
                null, null, null, null, true, 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.PARAM_ERROR.getCode()));
        verify(documentService, never()).importMarkdown(any(), any(), any());
    }

    @Test
    void syncOcrUploadStoresOriginalSoOriginalPreviewWorks() {
        // 图片只走同步 OCR；若不存原件，「查看原页」在图片/小扫描件上不可用
        when(registry.detect(any())).thenReturn(DocumentFormat.IMAGE);
        when(registry.parse(any())).thenReturn(new DocumentParseResult(
                "截图正文", DocumentFormat.IMAGE, "image-ocr", "ocr-v1-abc", null, List.of()));
        ImportResultVO imported = new ImportResultVO();
        imported.setDocumentId(500L);
        imported.setVersion(1);
        when(documentService.importMarkdown(any(), eq(7L), eq("tester"))).thenReturn(imported);
        when(originalFileStore.store(any(), anyString(), anyString(), eq(500L), eq(1)))
                .thenReturn(new OriginalFileStore.StoredOriginal("ref-1", 1024L, "sha-1"));

        DocumentUploadDTO dto = new DocumentUploadDTO();
        MockMultipartFile file = new MockMultipartFile(
                "file", "shot.png", "image/png", pngBytes());

        ImportResultVO result = service.upload(file, dto, 7L, "tester");

        ArgumentCaptor<OcrVersionMeta> meta = ArgumentCaptor.forClass(OcrVersionMeta.class);
        verify(documentService).attachOcrMeta(eq(500L), eq(1), meta.capture());
        assertThat(meta.getValue().originalRef()).isEqualTo("ref-1");
        assertThat(meta.getValue().originalSha256()).isEqualTo("sha-1");
        // 图片固定 1 页
        assertThat(meta.getValue().pageCount()).isEqualTo(1);
        // 响应里也要把页数带上，前端不用再查一次
        assertThat(result.getPageCount()).isEqualTo(1);
    }

    @Test
    void nonOcrUploadDoesNotStoreOriginal() throws Exception {
        when(registry.parse(any())).thenReturn(new DocumentParseResult(
                "# 需求", DocumentFormat.PDF, "pdf", "pdf-v1", null, List.of()));
        when(documentService.importMarkdown(any(), any(), any())).thenReturn(new ImportResultVO());

        DocumentUploadDTO dto = new DocumentUploadDTO();
        MockMultipartFile file = new MockMultipartFile(
                "file", "a.pdf", "application/pdf", "%PDF-1.7".getBytes(StandardCharsets.UTF_8));

        service.upload(file, dto, 7L, "tester");

        // 数字 PDF 有文本层，不需要原件
        verify(originalFileStore, never()).store(any(), any(), any(), any(), any());
        verify(documentService, never()).attachOcrMeta(any(), any(), any());
    }

    @Test
    void originalStoreFailureDoesNotBreakImport() throws Exception {
        when(registry.detect(any())).thenReturn(DocumentFormat.IMAGE);
        when(registry.parse(any())).thenReturn(new DocumentParseResult(
                "截图正文", DocumentFormat.IMAGE, "image-ocr", "ocr-v1-abc", null, List.of()));
        ImportResultVO imported = new ImportResultVO();
        imported.setDocumentId(500L);
        imported.setVersion(1);
        when(documentService.importMarkdown(any(), any(), any())).thenReturn(imported);
        when(originalFileStore.store(any(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("mongo down"));

        DocumentUploadDTO dto = new DocumentUploadDTO();
        MockMultipartFile file = new MockMultipartFile(
                "file", "shot.png", "image/png", pngBytes());

        // 原件存不下只告警，不能让用户重传一次
        assertThat(service.upload(file, dto, 7L, "tester")).isNotNull();
        verify(documentService).importMarkdown(any(), any(), any());
    }

    private byte[] pngBytes() {
        try (java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            javax.imageio.ImageIO.write(
                    new java.awt.image.BufferedImage(10, 10,
                            java.awt.image.BufferedImage.TYPE_INT_RGB), "png", out);
            return out.toByteArray();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
