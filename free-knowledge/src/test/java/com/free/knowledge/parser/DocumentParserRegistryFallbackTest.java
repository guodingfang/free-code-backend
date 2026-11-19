package com.free.knowledge.parser;

import com.free.common.constant.ResultCode;
import com.free.knowledge.config.KnowledgeProperties;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 同格式多解析器的回退语义：只有 1200 才回退，1001 / 1203 / 1204 必须原样抛出。
 */
class DocumentParserRegistryFallbackTest {

    private static final byte[] PDF = "%PDF-1.7\n...".getBytes(StandardCharsets.UTF_8);

    private final KnowledgeProperties properties = new KnowledgeProperties();
    private final DocumentTypeDetector detector = new DocumentTypeDetector(properties);

    @Test
    void fallsBackToNextParserOnEmptyResult() {
        StubParser textLayer = new StubParser(DocumentFormat.PDF, 0, "pdf", () -> {
            throw DocumentParseException.empty("未提取到正文（可能是扫描件）");
        });
        StubParser ocr = new StubParser(DocumentFormat.PDF, 10, "pdf-ocr",
                () -> result("pdf-ocr", "OCR 正文"));

        DocumentParseResult parsed = new DocumentParserRegistry(detector, List.of(textLayer, ocr))
                .parse(ParseInput.upload(PDF, "a.pdf", null));

        assertThat(parsed.parserId()).isEqualTo("pdf-ocr");
        assertThat(parsed.markdown()).isEqualTo("OCR 正文");
        assertThat(textLayer.calls()).isEqualTo(1);
        assertThat(ocr.calls()).isEqualTo(1);
    }

    @Test
    void doesNotFallBackOnParameterError() {
        AtomicInteger secondCalls = new AtomicInteger();
        StubParser textLayer = new StubParser(DocumentFormat.PDF, 0, "pdf", () -> {
            throw DocumentParseException.invalid("PDF 已加密");
        });
        StubParser ocr = new StubParser(DocumentFormat.PDF, 10, "pdf-ocr", () -> {
            secondCalls.incrementAndGet();
            return result("pdf-ocr", "不该走到这里");
        });

        assertThatThrownBy(() -> new DocumentParserRegistry(detector, List.of(textLayer, ocr))
                .parse(ParseInput.upload(PDF, "a.pdf", null)))
                .isInstanceOfSatisfying(DocumentParseException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1001);
                    assertThat(e.getMessage()).contains("加密");
                });
        assertThat(secondCalls.get()).isZero();
    }

    @Test
    void doesNotFallBackOnOcrUnavailable() {
        StubParser textLayer = new StubParser(DocumentFormat.PDF, 0, "pdf", () -> {
            throw DocumentParseException.empty("未提取到正文（可能是扫描件）");
        });
        StubParser ocr = new StubParser(DocumentFormat.PDF, 10, "pdf-ocr", () -> {
            throw new DocumentParseException(ResultCode.OCR_UNAVAILABLE.getCode(), "OCR 未启用");
        });

        assertThatThrownBy(() -> new DocumentParserRegistry(detector, List.of(textLayer, ocr))
                .parse(ParseInput.upload(PDF, "a.pdf", null)))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1203));
    }

    @Test
    void doesNotFallBackOnOcrUpstreamFailure() {
        StubParser textLayer = new StubParser(DocumentFormat.PDF, 0, "pdf", () -> {
            throw DocumentParseException.empty("未提取到正文（可能是扫描件）");
        });
        StubParser ocr = new StubParser(DocumentFormat.PDF, 10, "pdf-ocr", () -> {
            throw new DocumentParseException(ResultCode.OCR_UPSTREAM.getCode(), "OCR 服务不可用");
        });

        assertThatThrownBy(() -> new DocumentParserRegistry(detector, List.of(textLayer, ocr))
                .parse(ParseInput.upload(PDF, "a.pdf", null)))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1204));
    }

    @Test
    void keepsLowestOrderParserFirst() {
        List<DocumentParser> parsers = new ArrayList<>();
        parsers.add(new StubParser(DocumentFormat.PDF, 10, "pdf-ocr", () -> result("pdf-ocr", "OCR")));
        parsers.add(new StubParser(DocumentFormat.PDF, 0, "pdf", () -> result("pdf", "文本层")));

        DocumentParseResult parsed = new DocumentParserRegistry(detector, parsers)
                .parse(ParseInput.upload(PDF, "a.pdf", null));

        assertThat(parsed.parserId()).isEqualTo("pdf");
        assertThat(parsed.markdown()).isEqualTo("文本层");
    }

    @Test
    void rejectsFormatWithoutParser() {
        assertThatThrownBy(() -> new DocumentParserRegistry(detector, List.of())
                .parse(ParseInput.upload(PDF, "a.pdf", null)))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1001));
    }

    @Test
    void rejectsBlankParserOutput() {
        StubParser blank = new StubParser(DocumentFormat.PDF, 0, "pdf", () -> result("pdf", "   "));

        assertThatThrownBy(() -> new DocumentParserRegistry(detector, List.of(blank))
                .parse(ParseInput.upload(PDF, "a.pdf", null)))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1001));
    }

    private DocumentParseResult result(String parserId, String markdown) {
        return new DocumentParseResult(markdown, DocumentFormat.PDF, parserId, parserId + "-v1",
                null, List.of());
    }

    private static final class StubParser implements DocumentParser {

        private final DocumentFormat format;
        private final int order;
        private final String parserId;
        private final java.util.function.Supplier<DocumentParseResult> supplier;
        private final AtomicInteger calls = new AtomicInteger();

        private StubParser(DocumentFormat format, int order, String parserId,
                           java.util.function.Supplier<DocumentParseResult> supplier) {
            this.format = format;
            this.order = order;
            this.parserId = parserId;
            this.supplier = supplier;
        }

        int calls() {
            return calls.get();
        }

        @Override
        public DocumentFormat format() {
            return format;
        }

        @Override
        public String parserId() {
            return parserId;
        }

        @Override
        public String parserVersion() {
            return parserId + "-v1";
        }

        @Override
        public int order() {
            return order;
        }

        @Override
        public boolean supports(ParseInput input) {
            return true;
        }

        @Override
        public DocumentParseResult parse(ParseInput input) {
            calls.incrementAndGet();
            return supplier.get();
        }
    }
}
