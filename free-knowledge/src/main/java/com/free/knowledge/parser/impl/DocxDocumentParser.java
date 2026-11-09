package com.free.knowledge.parser.impl;

import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseException;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.DocumentParser;
import com.free.knowledge.parser.ParseInput;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFHyperlinkRun;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DOCX 解析器（Apache POI XWPF）。
 * <p>
 * 只支持 Office Open XML（.docx）；.doc 由检测器直接拒绝。
 * 已知限制：合并单元格、有序列表编号、修订痕迹、文本框/页眉页脚做近似或忽略。
 */
@Component
public class DocxDocumentParser implements DocumentParser {

    public static final String PARSER_ID = "docx";
    public static final String PARSER_VERSION = "docx-v1";

    private static final Pattern HEADING_STYLE =
            Pattern.compile("^(?:heading|标题)\\s*([1-6])$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMERIC_STYLE = Pattern.compile("^([1-6])$");

    static {
        // 防 zip bomb：POI 默认已限制，这里显式收紧并固定行为
        ZipSecureFile.setMinInflateRatio(0.01);
        ZipSecureFile.setMaxEntrySize(100L * 1024 * 1024);
        ZipSecureFile.setMaxTextSize(50L * 1024 * 1024);
    }

    @Override
    public DocumentFormat format() {
        return DocumentFormat.DOCX;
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
        return input.origin() == ParseInput.Origin.UPLOAD && "docx".equals(input.extension());
    }

    @Override
    public DocumentParseResult parse(ParseInput input) {
        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(input.content()))) {
            String markdown = render(document);
            String title = document.getProperties() == null
                    || document.getProperties().getCoreProperties() == null
                    ? null
                    : document.getProperties().getCoreProperties().getTitle();
            return new DocumentParseResult(markdown, format(), parserId(), parserVersion(),
                    trimToNull(title), List.of());
        } catch (DocumentParseException e) {
            throw e;
        } catch (Exception e) {
            throw DocumentParseException.invalid("DOCX 文件损坏或不是有效的 Office Open XML");
        }
    }

    private String render(XWPFDocument document) {
        StringBuilder markdown = new StringBuilder();
        for (IBodyElement element : document.getBodyElements()) {
            if (element instanceof XWPFParagraph paragraph) {
                appendParagraph(markdown, document, paragraph);
            } else if (element instanceof XWPFTable table) {
                appendTable(markdown, table);
            }
        }
        return markdown.toString().replaceAll("\n{3,}", "\n\n").strip();
    }

    private void appendParagraph(StringBuilder markdown, XWPFDocument document, XWPFParagraph paragraph) {
        String text = renderParagraph(document, paragraph).strip();
        if (text.isEmpty()) {
            return;
        }
        int headingLevel = headingLevel(paragraph);
        if (headingLevel > 0) {
            appendBlock(markdown, "#".repeat(headingLevel) + " " + text);
            return;
        }
        if (isPreformatted(paragraph)) {
            appendBlock(markdown, "```\n" + text + "\n```");
            return;
        }
        if (paragraph.getNumID() != null) {
            int level = paragraph.getNumIlvl() == null ? 0 : paragraph.getNumIlvl().intValue();
            appendBlock(markdown, "  ".repeat(Math.max(level, 0)) + "- " + text);
            return;
        }
        appendBlock(markdown, text);
    }

    private void appendTable(StringBuilder markdown, XWPFTable table) {
        List<List<String>> rows = new ArrayList<>();
        int columns = 0;
        for (XWPFTableRow row : table.getRows()) {
            List<String> cells = new ArrayList<>();
            for (XWPFTableCell cell : row.getTableCells()) {
                cells.add(escapeCell(cell.getText()));
            }
            columns = Math.max(columns, cells.size());
            rows.add(cells);
        }
        if (rows.isEmpty() || columns == 0) {
            return;
        }
        StringBuilder tableText = new StringBuilder();
        for (int i = 0; i < rows.size(); i++) {
            List<String> cells = new ArrayList<>(rows.get(i));
            while (cells.size() < columns) {
                cells.add("");
            }
            tableText.append('|').append(String.join("|", cells)).append("|\n");
            if (i == 0) {
                tableText.append('|');
                for (int c = 0; c < columns; c++) {
                    tableText.append(" --- |");
                }
                tableText.append('\n');
            }
        }
        appendBlock(markdown, tableText.toString().strip());
    }

    private String renderParagraph(XWPFDocument document, XWPFParagraph paragraph) {
        StringBuilder text = new StringBuilder();
        for (XWPFRun run : paragraph.getRuns()) {
            text.append(renderRun(document, run));
        }
        return text.toString().replaceAll("[\\t\\u000B]+", " ");
    }

    private String renderRun(XWPFDocument document, XWPFRun run) {
        List<?> pictures = run.getEmbeddedPictures();
        if ((run.text() == null || run.text().isEmpty()) && pictures != null && !pictures.isEmpty()) {
            return "[图片]";
        }
        String raw = run.text();
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String text;
        if (run instanceof XWPFHyperlinkRun hyperlinkRun) {
            String url = null;
            try {
                if (hyperlinkRun.getHyperlinkId() != null) {
                    url = document.getHyperlinkByID(hyperlinkRun.getHyperlinkId()) == null
                            ? null
                            : document.getHyperlinkByID(hyperlinkRun.getHyperlinkId()).getURL();
                }
            } catch (RuntimeException ignored) {
                // 链接关系损坏时退化为纯文本
            }
            text = url == null || url.isBlank()
                    ? escapeInline(raw)
                    : "[" + escapeLinkText(raw) + "](" + url + ")";
        } else {
            text = escapeInline(raw);
            if (run.isBold() && run.isItalic()) {
                text = "***" + text + "***";
            } else if (run.isBold()) {
                text = "**" + text + "**";
            } else if (run.isItalic()) {
                text = "*" + text + "*";
            }
            if (isMonospace(run) && !text.startsWith("`")) {
                text = "`" + text + "`";
            }
        }
        if (pictures != null && !pictures.isEmpty()) {
            text = text + " [图片]";
        }
        return text;
    }

    private boolean isMonospace(XWPFRun run) {
        String font = run.getFontFamily();
        if (font == null) {
            return false;
        }
        String lower = font.toLowerCase(Locale.ROOT);
        return lower.contains("mono") || lower.contains("courier") || lower.contains("consolas");
    }

    private boolean isPreformatted(XWPFParagraph paragraph) {
        String style = paragraph.getStyle();
        if (style == null) {
            return false;
        }
        String lower = style.toLowerCase(Locale.ROOT);
        return lower.contains("pre") || lower.contains("code");
    }

    private int headingLevel(XWPFParagraph paragraph) {
        try {
            CTPPr ppr = paragraph.getCTP().getPPr();
            if (ppr != null && ppr.getOutlineLvl() != null) {
                BigInteger value = ppr.getOutlineLvl().getVal();
                if (value != null) {
                    int level = value.intValue() + 1;
                    return Math.min(Math.max(level, 1), 6);
                }
            }
        } catch (RuntimeException ignored) {
            // 某些文档的 pPr 结构不完整，回退到样式判断
        }
        String style = paragraph.getStyle();
        if (style == null) {
            return 0;
        }
        String normalized = style.trim();
        Matcher heading = HEADING_STYLE.matcher(normalized);
        if (heading.matches()) {
            return Integer.parseInt(heading.group(1));
        }
        Matcher numeric = NUMERIC_STYLE.matcher(normalized);
        if (numeric.matches()) {
            return Integer.parseInt(numeric.group(1));
        }
        return 0;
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

    private String escapeCell(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\r", " ").replace("\n", " ").replace("|", "\\|").strip();
    }

    private String escapeInline(String value) {
        return value.replace("\\", "\\\\")
                .replace("`", "\\`")
                .replace("*", "\\*")
                .replace("_", "\\_");
    }

    private String escapeLinkText(String value) {
        return value.replace("[", "\\[").replace("]", "\\]");
    }

    private String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
