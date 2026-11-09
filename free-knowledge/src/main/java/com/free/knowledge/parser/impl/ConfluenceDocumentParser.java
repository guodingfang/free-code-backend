package com.free.knowledge.parser.impl;

import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseException;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.DocumentParser;
import com.free.knowledge.parser.ParseInput;
import com.free.knowledge.parser.confluence.ConfluenceStorageConverter;
import com.free.knowledge.parser.support.TextDecoding;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Confluence Storage Format 解析器。
 */
@Component
@RequiredArgsConstructor
public class ConfluenceDocumentParser implements DocumentParser {

    public static final String PARSER_ID = "confluence";
    public static final String PARSER_VERSION = "confluence-v1";

    private final ConfluenceStorageConverter converter;
    private final KnowledgeProperties properties;

    @Override
    public DocumentFormat format() {
        return DocumentFormat.CONFLUENCE_STORAGE;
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
        return input.origin() == ParseInput.Origin.CONFLUENCE;
    }

    @Override
    public DocumentParseResult parse(ParseInput input) {
        int maxChars = properties.getConfluence().getMaxPageChars();
        if (maxChars > 0 && input.content().length > maxChars) {
            throw DocumentParseException.invalid(
                    "Confluence 页面正文超过上限（" + input.content().length + " > " + maxChars + " 字节）");
        }
        String storage = TextDecoding.decode(input.content());
        ConfluenceStorageConverter.ConversionResult conversion =
                converter.convert(storage, input.titleHint());
        return new DocumentParseResult(conversion.markdown(), format(), parserId(), parserVersion(),
                input.titleHint(), conversion.warnings());
    }
}
