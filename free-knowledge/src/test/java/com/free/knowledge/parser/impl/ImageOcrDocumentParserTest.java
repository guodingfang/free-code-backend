package com.free.knowledge.parser.impl;

import com.free.knowledge.model.document.OcrPage;
import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseException;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.ParseInput;
import com.free.knowledge.service.OcrService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ImageOcrDocumentParserTest {

    private final OcrService ocrService = mock(OcrService.class);
    private final ImageOcrDocumentParser parser = new ImageOcrDocumentParser(ocrService);

    @Test
    void parsesImageThroughOcr() {
        when(ocrService.isConfigured()).thenReturn(true);
        when(ocrService.recognizeImage(any(), eq(1)))
                .thenReturn(new OcrPage(1, "截图里的正文", 0.92, false, 800, 600, "rapidocr", "pp-ocrv4"));
        when(ocrService.parserVersion("image-ocr")).thenReturn("ocr-v1-abcdef01");

        DocumentParseResult result = parser.parse(
                ParseInput.upload(new byte[]{1, 2, 3}, "截图.png", "image/png"));

        assertThat(result.format()).isEqualTo(DocumentFormat.IMAGE);
        assertThat(result.parserId()).isEqualTo("image-ocr");
        assertThat(result.parserVersion()).isEqualTo("ocr-v1-abcdef01");
        assertThat(result.markdown()).isEqualTo("截图里的正文");
        assertThat(result.titleHint()).isNull();
        assertThat(result.warnings()).isEmpty();
    }

    @Test
    void warnsOnLowConfidenceButStillReturnsText() {
        when(ocrService.isConfigured()).thenReturn(true);
        when(ocrService.recognizeImage(any(), anyInt()))
                .thenReturn(new OcrPage(1, "模糊正文", 0.31, true, 100, 100, "rapidocr", "pp-ocrv4"));
        when(ocrService.parserVersion("image-ocr")).thenReturn("ocr-v1-abcdef01");

        DocumentParseResult result = parser.parse(
                ParseInput.upload(new byte[]{1}, "a.jpg", "image/jpeg"));

        assertThat(result.warnings()).hasSize(1);
        assertThat(result.warnings().get(0)).contains("置信度偏低");
    }

    @Test
    void blankOcrResultIsEmptyDocument() {
        when(ocrService.isConfigured()).thenReturn(true);
        when(ocrService.recognizeImage(any(), anyInt()))
                .thenReturn(new OcrPage(1, "", 0.9, false, 10, 10, "rapidocr", "pp-ocrv4"));

        assertThatThrownBy(() -> parser.parse(
                ParseInput.upload(new byte[]{1}, "a.png", "image/png")))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1200));
    }

    @Test
    void unavailableOcrIsReportedAs1203() {
        when(ocrService.isConfigured()).thenReturn(false);

        assertThatThrownBy(() -> parser.parse(
                ParseInput.upload(new byte[]{1}, "a.png", "image/png")))
                .isInstanceOfSatisfying(DocumentParseException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1203);
                    assertThat(e.getMessage()).contains("OCR 未启用");
                });
    }

    @Test
    void supportsOnlyImageUploads() {
        assertThat(parser.supports(ParseInput.upload(new byte[]{1}, "a.tiff", null))).isTrue();
        assertThat(parser.supports(ParseInput.upload(new byte[]{1}, "a.pdf", null))).isFalse();
        assertThat(parser.supports(ParseInput.upload(new byte[]{1}, "截图.PNG", null))).isTrue();
        assertThat(parser.supports(ParseInput.confluence("<p/>", "1", "标题"))).isFalse();
        assertThat(parser.format()).isEqualTo(DocumentFormat.IMAGE);
    }
}
