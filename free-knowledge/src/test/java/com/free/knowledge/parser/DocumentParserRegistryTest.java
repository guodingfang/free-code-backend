package com.free.knowledge.parser;

import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.parser.confluence.ConfluenceStorageConverter;
import com.free.knowledge.parser.impl.ConfluenceDocumentParser;
import com.free.knowledge.parser.impl.MarkdownDocumentParser;
import com.free.knowledge.parser.impl.PlainTextDocumentParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentParserRegistryTest {

    private final KnowledgeProperties properties = new KnowledgeProperties();
    private final DocumentTypeDetector detector = new DocumentTypeDetector(properties);

    private DocumentParserRegistry registry(DocumentParser... extraParsers) {
        List<DocumentParser> parsers = new java.util.ArrayList<>();
        parsers.add(new MarkdownDocumentParser());
        parsers.add(new PlainTextDocumentParser());
        parsers.add(new ConfluenceDocumentParser(new ConfluenceStorageConverter(), properties));
        parsers.addAll(List.of(extraParsers));
        return new DocumentParserRegistry(detector, parsers);
    }

    @Test
    void selectsParserByDetectedFormatAndNormalizesNewlines() {
        DocumentParseResult result = registry().parse(ParseInput.upload(
                "# 标题\r\n\r\n正文".getBytes(StandardCharsets.UTF_8), "a.md", "text/markdown"));

        assertThat(result.format()).isEqualTo(DocumentFormat.MARKDOWN);
        assertThat(result.parserVersion()).isEqualTo("md-v1");
        assertThat(result.markdown()).isEqualTo("# 标题\n\n正文");
    }

    @Test
    void parsesConfluenceStorageWithTitle() {
        DocumentParseResult result = registry().parse(
                ParseInput.confluence("<p>正文</p>", "123", "页面标题"));

        assertThat(result.format()).isEqualTo(DocumentFormat.CONFLUENCE_STORAGE);
        assertThat(result.parserId()).isEqualTo("confluence");
        assertThat(result.parserVersion()).isEqualTo("confluence-v1");
        assertThat(result.markdown()).isEqualTo("# 页面标题\n\n正文");
    }

    @Test
    void rejectsBlankParserOutput() {
        DocumentParser emptyParser = new DocumentParser() {
            @Override
            public DocumentFormat format() {
                return DocumentFormat.TEXT;
            }

            @Override
            public String parserId() {
                return "text";
            }

            @Override
            public String parserVersion() {
                return "text-v1";
            }

            @Override
            public boolean supports(ParseInput input) {
                return true;
            }

            @Override
            public DocumentParseResult parse(ParseInput input) {
                return new DocumentParseResult("   ", DocumentFormat.TEXT, "text", "text-v1", null, List.of());
            }
        };

        // 同一格式现在按 order() 依次尝试：TEXT 上的 PlainTextDocumentParser 会先成功，
        // 所以这里只注册这个「输出空白」的解析器，专门验证空白输出必须报 1001
        DocumentParserRegistry registry =
                new DocumentParserRegistry(detector, List.of(emptyParser));

        assertThatThrownBy(() -> registry.parse(
                ParseInput.upload("正文".getBytes(StandardCharsets.UTF_8), "a.txt", "text/plain")))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1001));
    }

    @Test
    void rejectsFormatWithoutRegisteredParser() {
        DocumentParserRegistry registry = new DocumentParserRegistry(detector, List.of(new MarkdownDocumentParser()));

        assertThatThrownBy(() -> registry.parse(
                ParseInput.upload("%PDF-1.7\n".getBytes(StandardCharsets.UTF_8), "a.pdf", null)))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1001));
    }
}
