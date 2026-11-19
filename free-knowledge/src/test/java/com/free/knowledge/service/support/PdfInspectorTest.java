package com.free.knowledge.service.support;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PDF 路由探测：决定「走文本层还是 OCR」「同步还是异步」。
 */
class PdfInspectorTest {

    private static final PDType1Font FONT =
            new PDType1Font(Standard14Fonts.FontName.HELVETICA);

    @Test
    void reportsTextLayerForDigitalPdf() throws Exception {
        // 超过 TEXT_LAYER_THRESHOLD（40 字符）才算有文本层；真实文档一页远不止这些
        byte[] pdf = pdfWithText(
                "Contract volume is the settled volume for the month, measured in MWh, "
                        + "and the settlement price is the monthly weighted average.");

        PdfInspector.PdfInspection inspection = PdfInspector.inspect(pdf);

        assertThat(inspection.readable()).isTrue();
        assertThat(inspection.encrypted()).isFalse();
        assertThat(inspection.pageCount()).isEqualTo(1);
        assertThat(inspection.hasTextLayer()).isTrue();
    }

    @Test
    void reportsNoTextLayerForBlankPage() throws Exception {
        byte[] pdf = emptyPdf(2);

        PdfInspector.PdfInspection inspection = PdfInspector.inspect(pdf);

        assertThat(inspection.readable()).isTrue();
        assertThat(inspection.pageCount()).isEqualTo(2);
        assertThat(inspection.hasTextLayer()).isFalse();
    }

    @Test
    void flagsEncryptedPdf() throws Exception {
        AccessPermission permission = new AccessPermission();
        permission.setCanExtractContent(false);
        StandardProtectionPolicy policy =
                new StandardProtectionPolicy("owner", "user", permission);
        policy.setEncryptionKeyLength(128);

        byte[] pdf;
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(document, page)) {
                cs.beginText();
                cs.setFont(FONT, 12);
                cs.newLineAtOffset(72, 700);
                cs.showText("secret");
                cs.endText();
            }
            document.protect(policy);
            document.save(out);
            pdf = out.toByteArray();
        }

        PdfInspector.PdfInspection inspection = PdfInspector.inspect(pdf);

        assertThat(inspection.encrypted()).isTrue();
        assertThat(inspection.hasTextLayer()).isFalse();
    }

    @Test
    void handlesCorruptBytesWithoutThrowing() {
        PdfInspector.PdfInspection inspection =
                PdfInspector.inspect("not a pdf".getBytes());

        assertThat(inspection.readable()).isFalse();
        assertThat(inspection.hasTextLayer()).isFalse();
        assertThat(inspection.pageCount()).isZero();
    }

    @Test
    void handlesEmptyInput() {
        assertThat(PdfInspector.inspect(null).readable()).isFalse();
        assertThat(PdfInspector.inspect(new byte[0]).readable()).isFalse();
    }

    private byte[] pdfWithText(String text) throws Exception {
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(document, page)) {
                cs.beginText();
                cs.setFont(FONT, 12);
                cs.newLineAtOffset(72, 700);
                cs.showText(text);
                cs.endText();
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    private byte[] emptyPdf(int pages) throws Exception {
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int i = 0; i < pages; i++) {
                document.addPage(new PDPage());
            }
            document.save(out);
            return out.toByteArray();
        }
    }
}
