package com.free.knowledge.parser;

import com.free.knowledge.parser.support.TextDecoding;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 解析器注册表：格式判定 → 选择解析器 → 输出规范 Markdown。
 */
@Component
public class DocumentParserRegistry {

    private final DocumentTypeDetector detector;
    private final Map<DocumentFormat, DocumentParser> parsers = new EnumMap<>(DocumentFormat.class);

    public DocumentParserRegistry(DocumentTypeDetector detector, List<DocumentParser> parserList) {
        this.detector = detector;
        parserList.stream()
                .sorted(Comparator.comparingInt(DocumentParser::order))
                .forEach(parser -> parsers.put(parser.format(), parser));
    }

    public DocumentFormat detect(ParseInput input) {
        return detector.detect(input);
    }

    public DocumentParseResult parse(ParseInput input) {
        DocumentFormat format = detector.detect(input);
        DocumentParser parser = parsers.get(format);
        if (parser == null) {
            throw DocumentParseException.unsupported("暂不支持该文档格式: " + format);
        }
        DocumentParseResult result = parser.parse(input);
        if (result == null || result.markdown() == null || result.markdown().isBlank()) {
            String source = result == null ? format.name() : result.parserId();
            throw DocumentParseException.invalid(
                    "未提取到正文（解析器 " + source + "）：文档可能为空，"
                            + "或内容仅为图片 / 不支持的格式");
        }
        return new DocumentParseResult(
                TextDecoding.normalizeNewlines(result.markdown()).strip(),
                result.format(),
                result.parserId(),
                result.parserVersion(),
                result.titleHint(),
                result.warnings());
    }
}
