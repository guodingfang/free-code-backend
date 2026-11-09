package com.free.knowledge.parser;

import com.free.knowledge.config.KnowledgeProperties;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentTypeDetectorTest {

    private final DocumentTypeDetector detector = new DocumentTypeDetector(new KnowledgeProperties());

    @Test
    void detectsMarkdownAndText() {
        assertThat(detector.detect(ParseInput.upload("# 标题".getBytes(StandardCharsets.UTF_8),
                "a.md", "text/markdown"))).isEqualTo(DocumentFormat.MARKDOWN);
        assertThat(detector.detect(ParseInput.upload("正文".getBytes(StandardCharsets.UTF_8),
                "a.txt", "text/plain"))).isEqualTo(DocumentFormat.TEXT);
    }

    @Test
    void detectsPdfByMagicEvenWhenExtensionIsMissing() {
        byte[] pdf = "%PDF-1.7\n...".getBytes(StandardCharsets.UTF_8);

        assertThat(detector.detect(ParseInput.upload(pdf, "file", "application/pdf")))
                .isEqualTo(DocumentFormat.PDF);
    }

    @Test
    void rejectsLegacyDocWithActionableMessage() {
        byte[] ole2 = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, 0, 0, 0, 0};

        assertThatThrownBy(() -> detector.detect(ParseInput.upload(ole2, "old.doc", "application/msword")))
                .isInstanceOfSatisfying(DocumentParseException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1001);
                    assertThat(e.getMessage()).contains("另存为 .docx");
                });
    }

    @Test
    void rejectsExtensionAndContentMismatch() {
        assertThatThrownBy(() -> detector.detect(ParseInput.upload(
                "not a pdf".getBytes(StandardCharsets.UTF_8), "fake.pdf", "application/pdf")))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1001));
        assertThatThrownBy(() -> detector.detect(ParseInput.upload(
                zipWithEntries("word/document.xml"), "fake.md", "text/markdown")))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1001));
    }

    @Test
    void acceptsDocxOnlyWhenRequiredEntriesExist() {
        byte[] docx = zipWithEntries("[Content_Types].xml", "word/document.xml");
        assertThat(detector.detect(ParseInput.upload(docx, "a.docx", null))).isEqualTo(DocumentFormat.DOCX);

        byte[] notDocx = zipWithEntries("word/other.xml");
        assertThatThrownBy(() -> detector.detect(ParseInput.upload(notDocx, "a.docx", null)))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1001));
    }

    @Test
    void acceptsUtf16TextWithBom() {
        byte[] text = "中文文本".getBytes(StandardCharsets.UTF_16LE);
        byte[] withBom = new byte[text.length + 2];
        withBom[0] = (byte) 0xFF;
        withBom[1] = (byte) 0xFE;
        System.arraycopy(text, 0, withBom, 2, text.length);

        assertThat(detector.detect(ParseInput.upload(withBom, "a.txt", "text/plain")))
                .isEqualTo(DocumentFormat.TEXT);
    }

    @Test
    void acceptsGb18030Text() {
        byte[] gbk = "中文需求".getBytes(Charset.forName("GB18030"));

        assertThat(detector.detect(ParseInput.upload(gbk, "a.txt", "text/plain")))
                .isEqualTo(DocumentFormat.TEXT);
    }

    @Test
    void rejectsEmptyFile() {
        assertThatThrownBy(() -> detector.detect(ParseInput.upload(new byte[0], "a.md", null)))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1001));
    }

    private byte[] zipWithEntries(String... names) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(out)) {
                for (String name : names) {
                    zip.putNextEntry(new ZipEntry(name));
                    zip.write("<x/>".getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
            }
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
