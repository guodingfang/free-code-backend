package com.free.knowledge.parser.impl;

import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseException;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.DocumentParser;
import com.free.knowledge.parser.ParseInput;
import com.free.knowledge.parser.support.MarkdownEscaper;
import lombok.RequiredArgsConstructor;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * PDF 解析器（PDFBox 3）。
 * <p>
 * 只做「文本层」提取，不做 OCR：
 * <ul>
 *   <li>按字号相对正文的倍数推断标题层级；</li>
 *   <li>删除重复出现在页眉/页脚区域的跑动行与纯页码行；</li>
 *   <li>按行间距 / 句末标点合并段落。</li>
 * </ul>
 * 已知限制：表格按文本流提取、多栏可能交错、扫描件无文本层、缺少 ToUnicode 的 CJK PDF 可能乱码。
 */
@Component
@RequiredArgsConstructor
public class PdfDocumentParser implements DocumentParser {

    public static final String PARSER_ID = "pdf";
    public static final String PARSER_VERSION = "pdf-v1";

    private static final float HEADER_RATIO = 0.08f;
    private static final float FOOTER_RATIO = 0.92f;
    private static final float HEADING_FONT_RATIO = 1.15f;
    private static final int MAX_HEADING_CHARS = 120;
    private static final Pattern PAGE_NUMBER = Pattern.compile(
            "^(?:第\\s*\\d+\\s*页(?:\\s*/\\s*共\\s*\\d+\\s*页)?"
                    + "|page\\s*\\d+(?:\\s*(?:of|/)\\s*\\d+)?"
                    + "|[-–—\\s]*\\d{1,4}[-–—\\s]*)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TERMINAL_PUNCTUATION =
            Pattern.compile("[。！？；：.!?;:]$");
    private static final Pattern LIST_START = Pattern.compile("^(?:[-*•·]|\\d+[.)、])\\s*");

    private final KnowledgeProperties properties;

    @Override
    public DocumentFormat format() {
        return DocumentFormat.PDF;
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
        return input.origin() == ParseInput.Origin.UPLOAD && "pdf".equals(input.extension());
    }

    @Override
    public DocumentParseResult parse(ParseInput input) {
        try (PDDocument document = Loader.loadPDF(input.content())) {
            if (document.isEncrypted()) {
                throw DocumentParseException.invalid("PDF 已加密，无法解析，请解除密码后重试");
            }
            int pageCount = document.getNumberOfPages();
            if (pageCount <= 0) {
                throw DocumentParseException.invalid("PDF 没有页面");
            }
            int maxPages = properties.getUpload().getMaxPdfPages();
            if (maxPages > 0 && pageCount > maxPages) {
                throw DocumentParseException.invalid(
                        "PDF 页数超过上限（" + pageCount + " > " + maxPages + "）");
            }
            LineCollectingStripper stripper = new LineCollectingStripper();
            stripper.setSortByPosition(true);
            stripper.setStartPage(1);
            stripper.setEndPage(pageCount);
            stripper.getText(document);

            List<PageLine> lines = stripper.getLines();
            List<PageLine> cleaned = removeRunningLines(lines, pageCount);
            if (cleaned.isEmpty()) {
                throw DocumentParseException.empty(
                        "未提取到正文（可能是扫描件或图片型 PDF）");
            }
            Rendering rendering = render(cleaned);
            if (rendering.markdown().isBlank()) {
                throw DocumentParseException.empty(
                        "未提取到正文（可能是扫描件或图片型 PDF）");
            }
            List<String> warnings = new ArrayList<>();
            if (!rendering.headingsFound()) {
                warnings.add("未识别到标题结构，已按正文输出");
            }
            return new DocumentParseResult(rendering.markdown(), format(), parserId(), parserVersion(),
                    rendering.titleHint(), warnings);
        } catch (DocumentParseException e) {
            throw e;
        } catch (InvalidPasswordException e) {
            throw DocumentParseException.invalid("PDF 已加密，无法解析，请解除密码后重试");
        } catch (IOException e) {
            throw DocumentParseException.invalid("PDF 文件损坏或无法读取");
        }
    }

    private List<PageLine> removeRunningLines(List<PageLine> lines, int pageCount) {
        Map<String, Set<Integer>> pagesByKey = new HashMap<>();
        for (PageLine line : lines) {
            if (!isNearEdge(line) || line.text().length() > 100) {
                continue;
            }
            pagesByKey.computeIfAbsent(normalizeForRunningLine(line.text()), key -> new HashSet<>())
                    .add(line.page());
        }
        int threshold = Math.max(2, (int) Math.ceil(pageCount * 0.6));
        Set<String> running = new HashSet<>();
        pagesByKey.forEach((key, pages) -> {
            if (pages.size() >= threshold) {
                running.add(key);
            }
        });

        List<PageLine> kept = new ArrayList<>(lines.size());
        for (PageLine line : lines) {
            if (line.text().length() <= 20 && PAGE_NUMBER.matcher(line.text().strip()).matches()) {
                continue;
            }
            if (isNearEdge(line) && running.contains(normalizeForRunningLine(line.text()))) {
                continue;
            }
            kept.add(line);
        }
        return kept;
    }

    private Rendering render(List<PageLine> lines) {
        float bodySize = bodyFontSize(lines);
        Set<Float> headingSizes = new HashSet<>();
        for (PageLine line : lines) {
            if (isHeadingCandidate(line, bodySize)) {
                headingSizes.add(bucket(line.fontSize()));
            }
        }
        List<Float> tiers = headingSizes.stream()
                .sorted(Comparator.reverseOrder())
                .toList();
        Map<Float, Integer> levelBySize = new LinkedHashMap<>();
        for (int i = 0; i < tiers.size(); i++) {
            levelBySize.put(tiers.get(i), Math.min(i + 1, 3));
        }

        StringBuilder markdown = new StringBuilder();
        StringBuilder paragraph = new StringBuilder();
        PageLine previous = null;
        String titleHint = null;
        boolean headingsFound = false;

        for (PageLine line : lines) {
            if (isHeadingCandidate(line, bodySize)) {
                flushParagraph(markdown, paragraph);
                int level = levelBySize.getOrDefault(bucket(line.fontSize()), 1);
                appendBlock(markdown, "#".repeat(level) + " " + line.text().strip());
                headingsFound = true;
                if (titleHint == null && level == 1) {
                    titleHint = line.text().strip();
                }
                previous = null;
                continue;
            }
            if (previous != null && shouldBreak(previous, line)) {
                flushParagraph(markdown, paragraph);
            }
            appendLine(paragraph, line.text());
            previous = line;
        }
        flushParagraph(markdown, paragraph);
        return new Rendering(markdown.toString().strip(), titleHint, headingsFound);
    }

    private boolean shouldBreak(PageLine previous, PageLine current) {
        if (previous.page() != current.page()) {
            return true;
        }
        float fontSize = Math.max(previous.fontSize(), current.fontSize());
        float gap = current.y() - previous.y();
        if (gap < 0 || gap > fontSize * 1.8f) {
            return true;
        }
        if (Math.abs(previous.fontSize() - current.fontSize()) > 1.5f) {
            return true;
        }
        return TERMINAL_PUNCTUATION.matcher(previous.text().strip()).find();
    }

    private void appendLine(StringBuilder paragraph, String text) {
        String value = text.strip();
        if (value.isEmpty()) {
            return;
        }
        if (paragraph.isEmpty()) {
            paragraph.append(MarkdownEscaper.escapeLineStart(value));
            return;
        }
        char last = paragraph.charAt(paragraph.length() - 1);
        char first = value.charAt(0);
        if (isCjk(last) || isCjk(first) || isClosingPunctuation(first)) {
            paragraph.append(value);
        } else {
            paragraph.append(' ').append(value);
        }
    }

    private void flushParagraph(StringBuilder markdown, StringBuilder paragraph) {
        if (paragraph.isEmpty()) {
            return;
        }
        appendBlock(markdown, paragraph.toString());
        paragraph.setLength(0);
    }

    private void appendBlock(StringBuilder markdown, String block) {
        if (block == null || block.isBlank()) {
            return;
        }
        if (!markdown.isEmpty()) {
            markdown.append("\n\n");
        }
        markdown.append(block.strip());
    }

    private boolean isHeadingCandidate(PageLine line, float bodySize) {
        String text = line.text().strip();
        if (text.isEmpty() || text.length() > MAX_HEADING_CHARS) {
            return false;
        }
        if (line.fontSize() < bodySize * HEADING_FONT_RATIO || line.fontSize() < bodySize + 0.5f) {
            return false;
        }
        if (TERMINAL_PUNCTUATION.matcher(text).find()) {
            return false;
        }
        return !LIST_START.matcher(text).matches()
                && !PAGE_NUMBER.matcher(text).matches();
    }

    private float bodyFontSize(List<PageLine> lines) {
        Map<Integer, Integer> weightByBucket = new HashMap<>();
        for (PageLine line : lines) {
            int key = Math.round(line.fontSize() * 2);
            int weight = Math.max(line.text().length(), 1);
            weightByBucket.merge(key, weight, Integer::sum);
        }
        int bestKey = weightByBucket.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse(20);
        return Math.max(bestKey / 2.0f, 6.0f);
    }

    private float bucket(float fontSize) {
        return Math.round(fontSize * 2) / 2.0f;
    }

    private boolean isNearEdge(PageLine line) {
        return line.yRatio() < HEADER_RATIO || line.yRatio() > FOOTER_RATIO;
    }

    private String normalizeForRunningLine(String text) {
        String normalized = text.toLowerCase(Locale.ROOT)
                .replaceAll("\\d+", "#")
                .replaceAll("\\s+", " ")
                .strip();
        return normalized.length() > 80 ? normalized.substring(0, 80) : normalized;
    }

    private boolean isCjk(char c) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(c);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
                || block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS;
    }

    private boolean isClosingPunctuation(char c) {
        return "，。！？；：、）】》」』,.;:!?)]}".indexOf(c) >= 0;
    }

    private record Rendering(String markdown, String titleHint, boolean headingsFound) {
    }

    private record PageLine(int page, String text, float fontSize, float y, float yRatio) {
    }

    /**
     * 收集每行文本、字号与位置，供标题 / 页眉页脚 / 段落启发式使用。
     */
    private static final class LineCollectingStripper extends PDFTextStripper {

        private final List<PageLine> lines = new ArrayList<>();
        private float pageHeight;

        private LineCollectingStripper() throws IOException {
            super();
            setLineSeparator("\n");
        }

        private List<PageLine> getLines() {
            return lines;
        }

        @Override
        protected void startPage(PDPage page) throws IOException {
            super.startPage(page);
            pageHeight = page.getCropBox().getHeight();
        }

        @Override
        protected void writeString(String text, List<TextPosition> textPositions) throws IOException {
            if (text == null) {
                return;
            }
            String value = text.replace('\u00A0', ' ').replace("\r", "").replace("\n", "").strip();
            if (value.isEmpty() || textPositions == null || textPositions.isEmpty()) {
                return;
            }
            float fontSize = 0;
            for (TextPosition position : textPositions) {
                fontSize = Math.max(fontSize, position.getFontSizeInPt());
            }
            if (fontSize <= 0) {
                fontSize = 10;
            }
            float y = textPositions.get(0).getYDirAdj();
            float ratio = pageHeight <= 0 ? 0.5f : Math.min(Math.max(y / pageHeight, 0f), 1f);
            lines.add(new PageLine(getCurrentPageNo(), value, fontSize, y, ratio));
        }
    }
}
