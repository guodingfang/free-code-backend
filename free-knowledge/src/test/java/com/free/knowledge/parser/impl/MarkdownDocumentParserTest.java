package com.free.knowledge.parser.impl;

import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.ParseInput;
import com.free.knowledge.service.support.MarkdownParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class MarkdownDocumentParserTest {

    private final MarkdownDocumentParser parser = new MarkdownDocumentParser();

    @Test
    void keepsMarkdownAsIs() {
        byte[] content = "# 标题\n\n- 一\n- 二\n".getBytes(StandardCharsets.UTF_8);

        DocumentParseResult result = parser.parse(ParseInput.upload(content, "需求.md", "text/markdown"));

        assertThat(result.format()).isEqualTo(DocumentFormat.MARKDOWN);
        assertThat(result.parserId()).isEqualTo("markdown");
        assertThat(result.parserVersion()).isEqualTo(MarkdownParser.PARSER_VERSION);
        assertThat(result.markdown()).isEqualTo("# 标题\n\n- 一\n- 二\n");
        assertThat(result.warnings()).isEmpty();
    }

    @Test
    void stripsUtf8Bom() {
        byte[] body = "# 标题".getBytes(StandardCharsets.UTF_8);
        byte[] content = new byte[body.length + 3];
        content[0] = (byte) 0xEF;
        content[1] = (byte) 0xBB;
        content[2] = (byte) 0xBF;
        System.arraycopy(body, 0, content, 3, body.length);

        DocumentParseResult result = parser.parse(ParseInput.upload(content, "a.md", null));

        assertThat(result.markdown()).isEqualTo("# 标题");
    }

    @Test
    void fallsBackToGb18030() {
        byte[] content = "# 中文需求".getBytes(Charset.forName("GB18030"));

        DocumentParseResult result = parser.parse(ParseInput.upload(content, "a.md", null));

        assertThat(result.markdown()).isEqualTo("# 中文需求");
    }

    @Test
    void supportsOnlyMarkdownExtensionsFromUpload() {
        assertThat(parser.supports(ParseInput.upload(new byte[]{1}, "a.md", null))).isTrue();
        assertThat(parser.supports(ParseInput.upload(new byte[]{1}, "a.markdown", null))).isTrue();
        assertThat(parser.supports(ParseInput.upload(new byte[]{1}, "a.txt", null))).isFalse();
        assertThat(parser.supports(ParseInput.confluence("<p>x</p>", "1", "t"))).isFalse();
    }
}
