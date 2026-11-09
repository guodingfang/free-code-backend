package com.free.knowledge.parser.impl;

import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseException;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.ParseInput;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PdfDocumentParserTest {

    private final KnowledgeProperties properties = new KnowledgeProperties();
    private final PdfDocumentParser parser = new PdfDocumentParser(properties);

    private static final PDFont BOLD = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
    private static final PDFont REGULAR = new PDType1Font(Standard14Fonts.FontName.HELVETICA);

    @Test
    void detectsHeadingByFontSizeAndDropsHeaderFooter() throws Exception {
        byte[] pdf = twoPagePdf();

        DocumentParseResult result = parser.parse(ParseInput.upload(pdf, "需求.pdf", "application/pdf"));

        assertThat(result.format()).isEqualTo(DocumentFormat.PDF);
        assertThat(result.parserId()).isEqualTo("pdf");
        assertThat(result.parserVersion()).isEqualTo("pdf-v1");
        assertThat(result.markdown()).startsWith("# Requirement Document");
        assertThat(result.markdown()).contains("First body line");
        assertThat(result.markdown()).contains("Second body line");
        assertThat(result.markdown()).doesNotContain("ACME Confidential");
        assertThat(result.titleHint()).isEqualTo("Requirement Document");
        assertThat(result.warnings()).isEmpty();
    }

    @Test
    void warnsWhenNoHeadingStructure() throws Exception {
        byte[] pdf = singlePagePdf(12, "This is only body text without a heading.");

        DocumentParseResult result = parser.parse(ParseInput.upload(pdf, "a.pdf", null));

        assertThat(result.markdown()).isEqualTo("This is only body text without a heading.");
        assertThat(result.warnings()).containsExactly("未识别到标题结构，已按正文输出");
    }

    @Test
    void rejectsPageCountOverLimit() throws Exception {
        properties.getUpload().setMaxPdfPages(1);
        byte[] pdf = twoPagePdf();

        assertThatThrownBy(() -> parser.parse(ParseInput.upload(pdf, "a.pdf", null)))
                .isInstanceOfSatisfying(DocumentParseException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1001);
                    assertThat(e.getMessage()).contains("页数超过上限");
                });
    }

    @Test
    void rejectsEncryptedPdf() throws Exception {
        AccessPermission permission = new AccessPermission();
        permission.setCanExtractContent(false);
        StandardProtectionPolicy policy = new StandardProtectionPolicy("owner", "user", permission);
        policy.setEncryptionKeyLength(128);

        byte[] pdf;
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(document, page)) {
                writeLine(cs, REGULAR, 12, 72, 700, "secret");
            }
            document.protect(policy);
            document.save(out);
            pdf = out.toByteArray();
        }

        assertThatThrownBy(() -> parser.parse(ParseInput.upload(pdf, "a.pdf", null)))
                .isInstanceOfSatisfying(DocumentParseException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1001);
                    assertThat(e.getMessage()).contains("加密");
                });
    }

    @Test
    void rejectsPdfWithoutTextLayer() throws Exception {
        byte[] pdf;
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.addPage(new PDPage());
            document.save(out);
            pdf = out.toByteArray();
        }

        assertThatThrownBy(() -> parser.parse(ParseInput.upload(pdf, "a.pdf", null)))
                .isInstanceOfSatisfying(DocumentParseException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1200);
                    assertThat(e.getMessage()).contains("扫描件");
                });
    }

    @Test
    void rejectsCorruptedBytes() {
        assertThatThrownBy(() -> parser.parse(
                ParseInput.upload("not a pdf".getBytes(), "a.pdf", null)))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1001));
    }

    private byte[] twoPagePdf() throws Exception {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int pageNo = 1; pageNo <= 2; pageNo++) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(document, page)) {
                    writeLine(cs, REGULAR, 9, 72, 780, "ACME Confidential");
                    writeLine(cs, REGULAR, 9, 300, 20, String.valueOf(pageNo));
                    float y = 700;
                    if (pageNo == 1) {
                        writeLine(cs, BOLD, 24, 72, 720, "Requirement Document");
                        writeLine(cs, REGULAR, 12, 72, y, "First body line");
                        writeLine(cs, REGULAR, 12, 72, y - 16, "Second body line");
                    } else {
                        writeLine(cs, REGULAR, 12, 72, y, "Page two body text");
                    }
                }
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    private byte[] singlePagePdf(float size, String text) throws Exception {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(document, page)) {
                writeLine(cs, REGULAR, size, 72, 700, text);
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    private void writeLine(PDPageContentStream cs, PDFont font, float size,
                           float x, float y, String text) throws Exception {
        cs.beginText();
        cs.setFont(font, size);
        cs.newLineAtOffset(x, y);
        cs.showText(text);
        cs.endText();
    }
}
