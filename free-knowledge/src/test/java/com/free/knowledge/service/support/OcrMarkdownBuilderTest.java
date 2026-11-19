package com.free.knowledge.service.support;

import com.free.knowledge.model.document.OcrPage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OcrMarkdownBuilderTest {

    @Test
    void normalizesLineEndingsSpacesAndBlankLines() {
        String raw = "  第一行  \r\n\r\n\r\n第二行\t\r\n";

        assertThat(OcrMarkdownBuilder.normalize(raw)).isEqualTo("第一行\n\n第二行");
    }

    @Test
    void stripsControlAndZeroWidthChars() {
        String raw = "正\u0000文\u200B内容\uFEFF";

        assertThat(OcrMarkdownBuilder.normalize(raw)).isEqualTo("正 文内容");
    }

    @Test
    void escapesMarkdownLineStarts() {
        assertThat(OcrMarkdownBuilder.normalize("# 不是标题")).isEqualTo("\\# 不是标题");
        assertThat(OcrMarkdownBuilder.normalize("- 不是列表")).isEqualTo("\\- 不是列表");
        assertThat(OcrMarkdownBuilder.normalize("1. 不是有序列表")).isEqualTo("1\\. 不是有序列表");
    }

    @Test
    void handlesNullAndBlank() {
        assertThat(OcrMarkdownBuilder.normalize(null)).isEmpty();
        assertThat(OcrMarkdownBuilder.normalize("   \n\n  ")).isEmpty();
    }

    @Test
    void buildsMarkdownSkippingBlankPages() {
        List<OcrPage> pages = List.of(
                new OcrPage(1, "第一页", 0.9, false, 10, 10, "e", "m"),
                new OcrPage(2, "", 0.1, true, 10, 10, "e", "m"),
                new OcrPage(3, "第三页", 0.9, false, 10, 10, "e", "m"));

        assertThat(OcrMarkdownBuilder.build(pages, false)).isEqualTo("第一页\n\n第三页");
    }

    @Test
    void insertsPageMarkersWhenAsked() {
        List<OcrPage> pages = List.of(
                new OcrPage(1, "第一页", 0.9, false, 10, 10, "e", "m"),
                new OcrPage(2, "第二页", 0.9, false, 10, 10, "e", "m"));

        assertThat(OcrMarkdownBuilder.build(pages, true))
                .isEqualTo("<!-- page:1 -->\n\n第一页\n\n<!-- page:2 -->\n\n第二页");
    }

    @Test
    void emptyInputsProduceEmptyMarkdown() {
        assertThat(OcrMarkdownBuilder.build(List.of(), true)).isEmpty();
        assertThat(OcrMarkdownBuilder.build(null, true)).isEmpty();
        assertThat(OcrMarkdownBuilder.fromLines(List.of())).isEmpty();
    }

    @Test
    void fallsBackToLinesWhenTextIsMissing() {
        assertThat(OcrMarkdownBuilder.fromLines(List.of("第一行", "第二行")))
                .isEqualTo("第一行\n第二行");
    }
}
