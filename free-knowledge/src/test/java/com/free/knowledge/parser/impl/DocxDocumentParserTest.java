package com.free.knowledge.parser.impl;

import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseException;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.ParseInput;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocxDocumentParserTest {

    private final DocxDocumentParser parser = new DocxDocumentParser();

    @Test
    void rendersHeadingsMarksTablesAndOrder() throws Exception {
        byte[] docx = buildDocument();

        DocumentParseResult result = parser.parse(ParseInput.upload(docx, "需求.docx", null));

        assertThat(result.format()).isEqualTo(DocumentFormat.DOCX);
        assertThat(result.parserId()).isEqualTo("docx");
        assertThat(result.parserVersion()).isEqualTo("docx-v1");
        assertThat(result.titleHint()).isEqualTo("核心标题");
        assertThat(result.markdown()).isEqualTo(""
                + "# 需求文档\n\n"
                + "**重点**与*强调*内容\n\n"
                + "|字段|说明|\n"
                + "| --- | --- |\n"
                + "|a|b|\n\n"
                + "结尾段落");
    }

    @Test
    void detectsHeadingByStyleName() throws Exception {
        byte[] docx;
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph paragraph = document.createParagraph();
            paragraph.setStyle("Heading2");
            paragraph.createRun().setText("二级标题");
            document.write(out);
            docx = out.toByteArray();
        }

        DocumentParseResult result = parser.parse(ParseInput.upload(docx, "a.docx", null));

        assertThat(result.markdown()).isEqualTo("## 二级标题");
    }

    @Test
    void rejectsCorruptedFile() {
        assertThatThrownBy(() -> parser.parse(
                ParseInput.upload("not a docx".getBytes(), "a.docx", null)))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1001));
    }

    @Test
    void escapesMarkdownCharactersInline() throws Exception {
        byte[] docx;
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph paragraph = document.createParagraph();
            paragraph.createRun().setText("字段*必填*_值_");
            document.write(out);
            docx = out.toByteArray();
        }

        DocumentParseResult result = parser.parse(ParseInput.upload(docx, "a.docx", null));

        assertThat(result.markdown()).isEqualTo("字段\\*必填\\*\\_值\\_");
    }

    private byte[] buildDocument() throws Exception {
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.getProperties().getCoreProperties().setTitle("核心标题");

            XWPFParagraph heading = document.createParagraph();
            if (!heading.getCTP().isSetPPr()) {
                heading.getCTP().addNewPPr();
            }
            heading.getCTP().getPPr().addNewOutlineLvl().setVal(BigInteger.ZERO);
            heading.createRun().setText("需求文档");

            XWPFParagraph body = document.createParagraph();
            XWPFRun bold = body.createRun();
            bold.setBold(true);
            bold.setText("重点");
            body.createRun().setText("与");
            XWPFRun italic = body.createRun();
            italic.setItalic(true);
            italic.setText("强调");
            body.createRun().setText("内容");

            XWPFTable table = document.createTable(2, 2);
            table.getRow(0).getCell(0).setText("字段");
            table.getRow(0).getCell(1).setText("说明");
            table.getRow(1).getCell(0).setText("a");
            table.getRow(1).getCell(1).setText("b");

            document.createParagraph().createRun().setText("结尾段落");

            document.write(out);
            return out.toByteArray();
        }
    }
}
