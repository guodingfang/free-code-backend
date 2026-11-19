package com.free.knowledge.service.support;

import com.free.knowledge.model.document.OcrPage;
import com.free.knowledge.parser.support.MarkdownEscaper;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * OCR 文本 → 规范 Markdown。
 * <p>
 * OCR 输出与解析器输出不同：没有字号、没有样式，只有一坨带换行的文本。
 * 这里只做三件事——清掉控制字符与零宽字符、行首 Markdown 转义、按页拼接；
 * 不做版式还原（那是 P3 的表格 / 结构识别才能做的）。
 */
public final class OcrMarkdownBuilder {

    /** 保留换行与制表符，其它控制字符替换为空格 */
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");
    private static final Pattern ZERO_WIDTH = Pattern.compile("[\\u200B-\\u200D\\u2060\\uFEFF]");
    private static final Pattern TRAILING_SPACES = Pattern.compile("[ \\t]+$");
    private static final Pattern LEADING_SPACES = Pattern.compile("^[ \\t]+");
    private static final Pattern MANY_BLANK_LINES = Pattern.compile("\\n{3,}");

    private OcrMarkdownBuilder() {
    }

    /**
     * 规范化单页文本。
     * <p>
     * 每个非空行都做 Markdown 行首转义（避免 OCR 出的 "#"、"- "、"1. " 把正文变成结构）；
     * 连续空行折叠成一个，首尾空白去掉。
     */
    public static String normalize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');
        text = ZERO_WIDTH.matcher(text).replaceAll("");
        text = CONTROL_CHARS.matcher(text).replaceAll(" ");

        String[] lines = text.split("\n", -1);
        List<String> kept = new ArrayList<>(lines.length);
        for (String line : lines) {
            String value = LEADING_SPACES.matcher(TRAILING_SPACES.matcher(line).replaceAll(""))
                    .replaceAll("");
            kept.add(value.isEmpty() ? "" : MarkdownEscaper.escapeLineStart(value));
        }
        int from = 0;
        int to = kept.size();
        while (from < to && kept.get(from).isEmpty()) {
            from++;
        }
        while (to > from && kept.get(to - 1).isEmpty()) {
            to--;
        }
        String joined = String.join("\n", kept.subList(from, to));
        return MANY_BLANK_LINES.matcher(joined).replaceAll("\n\n").strip();
    }

    /**
     * 按页拼接为一份 Markdown。
     *
     * @param pageMarkers 是否插入 {@code <!-- page:N -->} 页标记（P2 与 chunk 页范围一起打开）
     */
    public static String build(List<OcrPage> pages, boolean pageMarkers) {
        if (pages == null || pages.isEmpty()) {
            return "";
        }
        StringBuilder markdown = new StringBuilder();
        for (OcrPage page : pages) {
            if (page == null || page.blank()) {
                continue;
            }
            if (!markdown.isEmpty()) {
                markdown.append("\n\n");
            }
            if (pageMarkers) {
                markdown.append("<!-- page:").append(page.pageNo()).append(" -->\n\n");
            }
            markdown.append(page.text().strip());
        }
        return markdown.toString().strip();
    }

    /** 行级结果兜底拼正文：部分引擎 text 为空但 lines 有值 */
    public static String fromLines(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return "";
        }
        return normalize(String.join("\n", lines));
    }
}
