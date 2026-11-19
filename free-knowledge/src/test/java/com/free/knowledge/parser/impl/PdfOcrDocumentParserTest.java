package com.free.knowledge.parser.impl;

import com.free.knowledge.model.document.OcrPage;
import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseException;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.ParseInput;
import com.free.knowledge.service.OcrService;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PdfOcrDocumentParserTest {

    private static final byte[] PDF = "%PDF-1.7\n...".getBytes(StandardCharsets.UTF_8);

    private final OcrService ocrService = mock(OcrService.class);
    private final PdfOcrDocumentParser parser = new PdfOcrDocumentParser(ocrService);

    @Test
    void rendersAllPagesAndReturnsMarkdown() {
        when(ocrService.isConfigured()).thenReturn(true);
        when(ocrService.recognizePdf(any(), any())).thenReturn(List.of(
                new OcrPage(1, "第一页", 0.9, false, 10, 10, "rapidocr", "pp-ocrv4"),
                new OcrPage(2, "第二页", 0.9, false, 10, 10, "rapidocr", "pp-ocrv4")));
        when(ocrService.markdown(any())).thenReturn("第一页\n\n第二页");
        when(ocrService.parserVersion("pdf-ocr")).thenReturn("ocr-v1-abcdef01");

        DocumentParseResult result = parser.parse(
                ParseInput.upload(PDF, "扫描件.pdf", "application/pdf"));

        assertThat(result.format()).isEqualTo(DocumentFormat.PDF);
        assertThat(result.parserId()).isEqualTo("pdf-ocr");
        assertThat(result.parserVersion()).isEqualTo("ocr-v1-abcdef01");
        assertThat(result.markdown()).isEqualTo("第一页\n\n第二页");
        assertThat(result.warnings()).isEmpty();
    }

    @Test
    void warnsWhenAnyPageHasLowConfidence() {
        when(ocrService.isConfigured()).thenReturn(true);
        when(ocrService.recognizePdf(any(), any())).thenReturn(List.of(
                new OcrPage(1, "清晰页", 0.95, false, 10, 10, "rapidocr", "pp-ocrv4"),
                new OcrPage(2, "模糊页", 0.2, true, 10, 10, "rapidocr", "pp-ocrv4")));
        when(ocrService.markdown(any())).thenReturn("清晰页\n\n模糊页");
        when(ocrService.parserVersion("pdf-ocr")).thenReturn("ocr-v1-abcdef01");

        DocumentParseResult result = parser.parse(
                ParseInput.upload(PDF, "扫描件.pdf", "application/pdf"));

        assertThat(result.warnings()).hasSize(1);
        assertThat(result.warnings().get(0)).contains("1/2");
    }

    @Test
    void blankMarkdownIsEmptyDocument() {
        when(ocrService.isConfigured()).thenReturn(true);
        when(ocrService.recognizePdf(any(), any())).thenReturn(List.of(
                new OcrPage(1, "", 0.1, true, 10, 10, "rapidocr", "pp-ocrv4")));
        when(ocrService.markdown(any())).thenReturn("");

        assertThatThrownBy(() -> parser.parse(
                ParseInput.upload(PDF, "空.pdf", "application/pdf")))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1200));
    }

    @Test
    void unavailableOcrIsReportedAs1203() {
        when(ocrService.isConfigured()).thenReturn(false);

        assertThatThrownBy(() -> parser.parse(
                ParseInput.upload(PDF, "扫描件.pdf", "application/pdf")))
                .isInstanceOfSatisfying(DocumentParseException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1203);
                    assertThat(e.getMessage()).contains("扫描件");
                });
    }

    @Test
    void isOrderedAfterTextLayerParserAndOnlyHandlesPdf() {
        assertThat(parser.order()).isEqualTo(10);
        assertThat(parser.format()).isEqualTo(DocumentFormat.PDF);
        assertThat(parser.parserId()).isEqualTo("pdf-ocr");
        assertThat(parser.supports(ParseInput.upload(PDF, "a.pdf", null))).isTrue();
        assertThat(parser.supports(ParseInput.upload(PDF, "a.docx", null))).isFalse();
    }
}
