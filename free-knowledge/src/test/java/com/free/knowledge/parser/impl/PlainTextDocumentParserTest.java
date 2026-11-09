package com.free.knowledge.parser.impl;

import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.ParseInput;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class PlainTextDocumentParserTest {

    private final PlainTextDocumentParser parser = new PlainTextDocumentParser();

    @Test
    void keepsParagraphsAndNormalizesNewlines() {
        byte[] content = "第一段第一行\r\n第一段第二行\r\n\r\n第二段".getBytes(StandardCharsets.UTF_8);

        DocumentParseResult result = parser.parse(ParseInput.upload(content, "a.txt", "text/plain"));

        assertThat(result.format()).isEqualTo(DocumentFormat.TEXT);
        assertThat(result.parserId()).isEqualTo("text");
        assertThat(result.parserVersion()).isEqualTo("text-v1");
        assertThat(result.markdown()).isEqualTo("第一段第一行\n第一段第二行\n\n第二段");
    }

    @Test
    void escapesLineStartOnly() {
        byte[] content = ("# 不是标题\n"
                + "- 不是列表\n"
                + "> 不是引用\n"
                + "1. 不是有序列表\n"
                + "正文里的 # 和 * 保持原样").getBytes(StandardCharsets.UTF_8);

        DocumentParseResult result = parser.parse(ParseInput.upload(content, "a.txt", null));

        assertThat(result.markdown()).isEqualTo("\\# 不是标题\n"
                + "\\- 不是列表\n"
                + "\\> 不是引用\n"
                + "1\\. 不是有序列表\n"
                + "正文里的 # 和 * 保持原样");
    }

    @Test
    void dropsBlankParagraphs() {
        byte[] content = "\n\n第一段\n\n\n\n第二段\n\n".getBytes(StandardCharsets.UTF_8);

        DocumentParseResult result = parser.parse(ParseInput.upload(content, "a.txt", null));

        assertThat(result.markdown()).isEqualTo("第一段\n\n第二段");
    }
}
