package com.free.knowledge.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.common.exception.BusinessException;
import com.free.knowledge.model.document.OcrPage;
import com.free.knowledge.model.dto.DocumentOcrPayload;
import com.free.knowledge.model.entity.RqTask;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.OcrService;
import com.free.knowledge.service.OriginalFileStore;
import com.free.knowledge.service.TaskService;
import com.free.knowledge.service.support.TaskTypes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 异步 OCR 任务：原件 → 识别 → 追加版本 → 补写页数 / 原件定位。
 */
class DocumentOcrTaskHandlerTest {

    private final DocumentService documentService = mock(DocumentService.class);
    private final OcrService ocrService = mock(OcrService.class);
    private final OriginalFileStore originalFileStore = mock(OriginalFileStore.class);
    private final TaskService taskService = mock(TaskService.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final DocumentOcrTaskHandler handler = new DocumentOcrTaskHandler(
            documentService, ocrService, originalFileStore, objectMapper, taskService);

    private final byte[] original = "%PDF-1.7 scanned".getBytes();

    @BeforeEach
    void setUp() {
        when(ocrService.isConfigured()).thenReturn(true);
        when(originalFileStore.load("ref-1")).thenReturn(Optional.of(original));
    }

    @Test
    void recognizesPdfAndWritesVersionWithPageMeta() throws Exception {
        when(ocrService.recognizePdf(any(), any())).thenReturn(List.of(
                new OcrPage(1, "第一页", 0.9, false, 10, 10, "rapidocr", "pp-ocrv4"),
                new OcrPage(2, "第二页", 0.9, false, 10, 10, "rapidocr", "pp-ocrv4")));
        when(ocrService.markdown(any())).thenReturn("<!-- page:1 -->\n\n第一页\n\n<!-- page:2 -->\n\n第二页");
        when(ocrService.parserVersion("pdf-ocr")).thenReturn("ocr-v1-abcdef01");
        ImportResultVO imported = new ImportResultVO();
        imported.setVersion(3);
        when(documentService.importMarkdown(any(), eq(7L), eq("tester"))).thenReturn(imported);

        handler.execute(task(pdfPayload()));

        ArgumentCaptor<com.free.knowledge.model.command.DocumentImportCommand> captor =
                ArgumentCaptor.forClass(com.free.knowledge.model.command.DocumentImportCommand.class);
        verify(documentService).importMarkdown(captor.capture(), eq(7L), eq("tester"));
        var command = captor.getValue();
        assertThat(command.documentId()).isEqualTo(100L);
        assertThat(command.parserId()).isEqualTo("pdf-ocr");
        assertThat(command.parserVersion()).isEqualTo("ocr-v1-abcdef01");
        assertThat(command.markdown()).contains("第一页").contains("第二页");

        ArgumentCaptor<com.free.knowledge.model.command.OcrVersionMeta> meta =
                ArgumentCaptor.forClass(com.free.knowledge.model.command.OcrVersionMeta.class);
        verify(documentService).attachOcrMeta(eq(100L), eq(3), meta.capture());
        assertThat(meta.getValue().pageCount()).isEqualTo(2);
        assertThat(meta.getValue().originalRef()).isEqualTo("ref-1");
        assertThat(meta.getValue().originalSha256()).isEqualTo("sha-1");
    }

    @Test
    void singleImageUsesImageParser() throws Exception {
        when(ocrService.recognizeImage(any(), eq(1))).thenReturn(
                new OcrPage(1, "截图正文", 0.95, false, 800, 600, "rapidocr", "pp-ocrv4"));
        when(ocrService.markdown(any())).thenReturn("截图正文");
        when(ocrService.parserVersion("image-ocr")).thenReturn("ocr-v1-12345678");
        ImportResultVO imported = new ImportResultVO();
        imported.setVersion(1);
        when(documentService.importMarkdown(any(), any(), any())).thenReturn(imported);

        handler.execute(task(imagePayload()));

        ArgumentCaptor<com.free.knowledge.model.command.DocumentImportCommand> captor =
                ArgumentCaptor.forClass(com.free.knowledge.model.command.DocumentImportCommand.class);
        verify(documentService).importMarkdown(captor.capture(), any(), any());
        assertThat(captor.getValue().parserId()).isEqualTo("image-ocr");

        ArgumentCaptor<com.free.knowledge.model.command.OcrVersionMeta> meta =
                ArgumentCaptor.forClass(com.free.knowledge.model.command.OcrVersionMeta.class);
        verify(documentService).attachOcrMeta(eq(200L), eq(1), meta.capture());
        assertThat(meta.getValue().pageCount()).isEqualTo(1);
    }

    @Test
    void missingOriginalFailsWithoutImporting() {
        when(originalFileStore.load("ref-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> handler.execute(task(pdfPayload())))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1100));
        verify(documentService, never()).importMarkdown(any(), any(), any());
    }

    @Test
    void unavailableOcrFailsFast() {
        when(ocrService.isConfigured()).thenReturn(false);

        assertThatThrownBy(() -> handler.execute(task(pdfPayload())))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1203));
    }

    @Test
    void blankOcrResultFailsWithoutImporting() {
        when(ocrService.recognizePdf(any(), any())).thenReturn(List.of(
                new OcrPage(1, "", 0.1, true, 10, 10, "rapidocr", "pp-ocrv4")));
        when(ocrService.markdown(any())).thenReturn("");

        assertThatThrownBy(() -> handler.execute(task(pdfPayload())))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1200));
        verify(documentService, never()).importMarkdown(any(), any(), any());
    }

    @Test
    void missingPayloadFails() {
        RqTask task = baseTask();
        task.setPayloadJson("");

        assertThatThrownBy(() -> handler.execute(task))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void taskTypeIsDocumentOcr() {
        assertThat(handler.taskType()).isEqualTo(TaskTypes.DOCUMENT_OCR);
    }

    private RqTask task(DocumentOcrPayload payload) {
        RqTask task = baseTask();
        try {
            task.setPayloadJson(objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return task;
    }

    private RqTask baseTask() {
        RqTask task = new RqTask();
        task.setId(9L);
        task.setTaskType(TaskTypes.DOCUMENT_OCR);
        task.setBizId(100L);
        task.setCreatedBy(7L);
        task.setOperator("tester");
        return task;
    }

    private DocumentOcrPayload pdfPayload() {
        return new DocumentOcrPayload(100L, "ref-1", 1024L, "sha-1",
                "scan.pdf", "application/pdf", "pdf-ocr", "ch", 200, true,
                "扫描件", "requirement", "internal", List.of("ocr"), 5L);
    }

    private DocumentOcrPayload imagePayload() {
        return new DocumentOcrPayload(200L, "ref-1", 1024L, "sha-1",
                "shot.png", "image/png", "image-ocr", "ch", 200, true,
                "截图", "other", "internal", List.of(), null);
    }
}
