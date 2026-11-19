package com.free.knowledge.client.yuque;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 语雀导出 Markdown 的归一化。
 * <p>
 * 语雀的 Markdown 接口会原样吐出新编辑器写入的内联 HTML：标题常写成
 * {@code # 1 <font style="color:#000000;">概述</font>}，表格单元格里带
 * {@code <br/>} 与 {@code :::info} 提示块。这些内容如果直接进
 * {@code MarkdownParser}，会出现两个问题：
 * <ul>
 *   <li>commonmark 的 {@code TextContentRenderer} 对 {@code HtmlInline} 只做
 *       {@code writeText(getLiteral())}，标签会原样留在标题大纲与 chunk 路径里；</li>
 *   <li>{@code <br/>} 留在 Markdown 表格行内会把一行拆成两行，表格结构失效。</li>
 * </ul>
 * 本类只做纯文本清洗：不请求网络、不下载图片、不执行脚本。
 * <p>
 * 幂等性：清洗后不再含被剥离的标签与实体，重复调用结果不变（单测钉住）。
 */
@Component
public class YuqueMarkdownNormalizer {

    /** 解析器标识，落 rq_doc_contents.source_format */
    public static final String PARSER_ID = "yuque-markdown";

    /**
     * 归一化规则版本，参与 {@code ContentHash}。
     * 修改清洗规则（例如新增要剥离的标签）时必须递增，否则同一篇文档不会生成新版本。
     */
    public static final String PARSER_VERSION = "yq-v1";

    /** 语雀会写入的行内标签；只剥离这些，避免把正文里的尖括号当标签删掉 */
    private static final Pattern INLINE_TAG = Pattern.compile(
            "</?(font|span|u|mark|sub|sup|strong|b|em|i|del|ins|s|small|big|center|div|p|code)"
                    + "(\\s[^<>]*)?/?>",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern BR_TAG = Pattern.compile("<br\\s*/?>", Pattern.CASE_INSENSITIVE);

    /** 语雀提示块标记：:::info / :::warning / :::tip / :::note / :::danger / ::: */
    private static final Pattern CALLOUT_OPEN = Pattern.compile(
            "^:::\\s*(info|warning|tip|note|danger|success|caution)\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CALLOUT_CLOSE = Pattern.compile("^:::\\s*$");

    /**
     * 表格单元格内的提示标记：语雀允许把 {@code :::info} 写进格子
     * （如「新能源数据源」里的模板说明），这类标记直接去掉，保留文字。
     */
    private static final Pattern CALLOUT_INLINE = Pattern.compile(
            ":::\\s*(info|warning|tip|note|danger|success|caution)?\\s*", Pattern.CASE_INSENSITIVE);

    private static final Pattern TABLE_ROW = Pattern.compile("^\\s*\\|.*\\|?\\s*$");
    private static final Pattern MANY_BLANK_LINES = Pattern.compile("\\n{3,}");

    /**
     * 清洗语雀 Markdown。
     *
     * @param markdown 语雀 {@code /markdown} 接口返回的原文，可为 null
     * @return 可直接交给 {@code DocumentService.importMarkdown} 的规范 Markdown
     */
    public String normalize(String markdown) {
        if (markdown == null || markdown.isBlank()) {
            return "";
        }
        String text = markdown.replace("\r\n", "\n").replace('\r', '\n');

        List<String> lines = List.of(text.split("\n", -1));
        StringBuilder out = new StringBuilder(text.length());
        boolean inCallout = false;
        boolean first = true;

        for (String rawLine : lines) {
            boolean tableRow = TABLE_ROW.matcher(rawLine).matches();
            String line = tableRow ? normalizeTableRow(rawLine) : normalizeTextLine(rawLine);

            // 提示块只在非表格行里成块转换；表格行已在上面就地去掉标记
            if (!tableRow) {
                Matcher open = CALLOUT_OPEN.matcher(line.trim());
                if (open.matches()) {
                    if (!first && out.length() > 0 && out.charAt(out.length() - 1) != '\n') {
                        out.append('\n');
                    }
                    inCallout = true;
                    first = false;
                    continue;
                }
                if (inCallout && CALLOUT_CLOSE.matcher(line.trim()).matches()) {
                    inCallout = false;
                    first = false;
                    out.append('\n');
                    continue;
                }
            }

            if (!first) {
                out.append('\n');
            }
            first = false;
            if (inCallout && !line.isBlank()) {
                out.append("> ").append(line);
            } else {
                out.append(line);
            }
        }

        String result = out.toString();
        // 提示块可能产生单独的 "> " 空行，去掉尾部空白后统一压缩空行
        result = result.replaceAll("(?m)^>\\s*$", "");
        result = MANY_BLANK_LINES.matcher(result).replaceAll("\n\n");
        return result.strip();
    }

    /** 表格行：{@code <br/>} 降级为空格，否则会拆散行列结构 */
    private String normalizeTableRow(String line) {
        String stripped = INLINE_TAG.matcher(line).replaceAll("");
        stripped = BR_TAG.matcher(stripped).replaceAll(" ");
        stripped = CALLOUT_INLINE.matcher(stripped).replaceAll("");
        return decodeEntities(stripped).stripTrailing();
    }

    /** 普通行：{@code <br/>} 保留为换行 */
    private String normalizeTextLine(String line) {
        String stripped = INLINE_TAG.matcher(line).replaceAll("");
        stripped = BR_TAG.matcher(stripped).replaceAll("\n");
        return decodeEntities(stripped).stripTrailing();
    }

    private String decodeEntities(String value) {
        if (value.indexOf('&') < 0) {
            return value;
        }
        return value
                .replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&amp;", "&");
    }

    /**
     * 判断某段内容归一化后是否还有可入库的正文。
     * <p>
     * 只有图片、没有任何文字的文档视为空（语雀里常见「只有一张画板」的占位文档）；
     * 标题文字本身算正文，因为它至少说明了这篇文档讲什么。
     */
    public boolean hasText(String normalized) {
        if (normalized == null || normalized.isBlank()) {
            return false;
        }
        String withoutImages = normalized.replaceAll("!\\[[^\\]]*]\\([^)]*\\)", " ");
        String withoutMarks = withoutImages.replaceAll("[|\\->*_`#\\s]+", "");
        return !withoutMarks.isBlank();
    }
}
