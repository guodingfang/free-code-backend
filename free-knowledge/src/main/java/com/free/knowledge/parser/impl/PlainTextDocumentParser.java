package com.free.knowledge.parser.impl;

import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.DocumentParser;
import com.free.knowledge.parser.ParseInput;
import com.free.knowledge.parser.support.MarkdownEscaper;
import com.free.knowledge.parser.support.TextDecoding;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 纯文本解析器：按空行分段，并转义行首会被误读为 Markdown 语法的字符。
 */
@Component
public class PlainTextDocumentParser implements DocumentParser {

    public static final String PARSER_ID = "text";
    public static final String PARSER_VERSION = "text-v1";

    @Override
    public DocumentFormat format() {
        return DocumentFormat.TEXT;
    }

    @Override
    public String parserId() {
        return PARSER_ID;
    }

    @Override
    public String parserVersion() {
        return PARSER_VERSION;
    }

    @Override
    public boolean supports(ParseInput input) {
        return input.origin() == ParseInput.Origin.UPLOAD && "txt".equals(input.extension());
    }

    @Override
    public DocumentParseResult parse(ParseInput input) {
        String text = TextDecoding.decode(input.content());
        String normalized = TextDecoding.normalizeNewlines(text);
        StringBuilder markdown = new StringBuilder();
        for (String paragraph : normalized.split("\n{2,}")) {
            String block = paragraph.strip();
            if (block.isEmpty()) {
                continue;
            }
            if (!markdown.isEmpty()) {
                markdown.append("\n\n");
            }
            String[] lines = block.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) {
                    markdown.append('\n');
                }
                markdown.append(MarkdownEscaper.escapeLineStart(lines[i]));
            }
        }
        return new DocumentParseResult(markdown.toString(), format(), parserId(), parserVersion(),
                null, List.of());
    }
}
