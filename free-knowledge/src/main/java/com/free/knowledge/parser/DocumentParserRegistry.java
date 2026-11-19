package com.free.knowledge.parser;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.parser.support.TextDecoding;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 解析器注册表：格式判定 → 选择解析器 → 输出规范 Markdown。
 * <p>
 * 同一格式可以有多个解析器（目前只有 PDF：文本层 → OCR 兜底），按 {@link DocumentParser#order()}
 * 依次尝试。**只有 1200（格式合法但没有正文）才回退**：1001 参数/格式错误、1203 OCR 未配置、
 * 1204 上游失败都必须原样抛出，否则会把「加密 PDF」当成「扫描件」重试一遍。
 */
@Component
public class DocumentParserRegistry {

    private final DocumentTypeDetector detector;
    private final Map<DocumentFormat, List<DocumentParser>> parsers = new EnumMap<>(DocumentFormat.class);

    public DocumentParserRegistry(DocumentTypeDetector detector, List<DocumentParser> parserList) {
        this.detector = detector;
        parserList.stream()
                .sorted(Comparator.comparingInt(DocumentParser::order))
                .forEach(parser -> parsers
                        .computeIfAbsent(parser.format(), key -> new ArrayList<>())
                        .add(parser));
    }

    public DocumentFormat detect(ParseInput input) {
        return detector.detect(input);
    }

    public DocumentParseResult parse(ParseInput input) {
        return parse(input, null);
    }

    /**
     * 按指定解析器解析。
     * <p>
     * {@code parserId} 为 null 时按格式走有序链（文本层 → OCR 兜底）；
     * 指定时只跑该解析器，用于 {@code ocr=force}（跳过文本层强制 OCR）。
     */
    public DocumentParseResult parse(ParseInput input, String parserId) {
        DocumentFormat format = detector.detect(input);
        List<DocumentParser> chain = parsers.get(format);
        if (chain == null || chain.isEmpty()) {
            throw DocumentParseException.unsupported("暂不支持该文档格式: " + format);
        }
        List<DocumentParser> candidates = parserId == null
                ? chain
                : chain.stream().filter(parser -> parserId.equals(parser.parserId())).toList();
        if (candidates.isEmpty()) {
            throw DocumentParseException.unsupported(
                    "格式 " + format + " 没有解析器 " + parserId);
        }

        BusinessException lastEmpty = null;
        for (DocumentParser parser : candidates) {
            try {
                DocumentParseResult result = parser.parse(input);
                if (result == null || result.markdown() == null || result.markdown().isBlank()) {
                    throw DocumentParseException.invalid(
                            "未提取到正文（解析器 " + format.name() + "）：文档可能为空，"
                                    + "或内容仅为图片 / 不支持的格式");
                }
                return new DocumentParseResult(
                        TextDecoding.normalizeNewlines(result.markdown()).strip(),
                        result.format(),
                        result.parserId(),
                        result.parserVersion(),
                        result.titleHint(),
                        result.warnings());
            } catch (BusinessException e) {
                if (e.getCode() != ResultCode.BUSINESS_ERROR.getCode()) {
                    throw e;
                }
                // 1200：格式合法但没有正文，可能是扫描件，交给链路上的下一个解析器
                lastEmpty = e;
                if (parserId != null) {
                    break;
                }
            }
        }
        throw lastEmpty == null
                ? DocumentParseException.invalid("未提取到正文（解析器 " + format.name() + "）")
                : lastEmpty;
    }
}
