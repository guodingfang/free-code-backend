package com.free.knowledge.parser.impl;

import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.DocumentParser;
import com.free.knowledge.parser.ParseInput;
import com.free.knowledge.parser.support.TextDecoding;
import com.free.knowledge.service.support.MarkdownParser;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Markdown 直通解析器：上传 .md 与粘贴 contentMd 使用同一个 parserVersion，
 * 因此两条入口对相同内容可以命中同一条幂等 hash。
 */
@Component
public class MarkdownDocumentParser implements DocumentParser {

    public static final String PARSER_ID = "markdown";

    @Override
    public DocumentFormat format() {
        return DocumentFormat.MARKDOWN;
    }

    @Override
    public String parserId() {
        return PARSER_ID;
    }

    @Override
    public String parserVersion() {
        return MarkdownParser.PARSER_VERSION;
    }

    @Override
    public boolean supports(ParseInput input) {
        return input.origin() == ParseInput.Origin.UPLOAD
                && ("md".equals(input.extension()) || "markdown".equals(input.extension()));
    }

    @Override
    public DocumentParseResult parse(ParseInput input) {
        String markdown = TextDecoding.decode(input.content());
        return new DocumentParseResult(markdown, format(), parserId(), parserVersion(),
                null, List.of());
    }
}
