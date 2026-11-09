package com.free.knowledge.parser.confluence;

import com.free.knowledge.parser.support.MarkdownEscaper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Confluence Storage Format（XHTML）→ Markdown。
 * <p>
 * 只做纯文本转换：不请求网络、不加载图片/外部资源、不执行脚本。
 * 未知宏如果有 rich-text-body 就渲染正文，否则丢弃并产生 warning。
 */
@Component
public class ConfluenceStorageConverter {

    private static final Set<String> BLOCK_TAGS = Set.of(
            "h1", "h2", "h3", "h4", "h5", "h6", "p", "ul", "ol", "table", "blockquote",
            "pre", "hr", "div", "section", "article", "aside", "header", "footer", "main",
            "figure", "figcaption", "ac:structured-macro", "ac:task-list", "ac:layout",
            "ac:layout-section", "ac:layout-cell", "ac:rich-text-body", "ac:task");
    private static final Set<String> CALLOUT_MACROS = Set.of("info", "note", "warning", "tip", "panel");
    private static final Pattern H1_LINE = Pattern.compile("(?m)^#\\s+");

    public ConversionResult convert(String storageXhtml, String pageTitle) {
        List<String> warnings = new ArrayList<>();
        Document document = Jsoup.parse(storageXhtml == null ? "" : storageXhtml, "", Parser.xmlParser());
        document.outputSettings().prettyPrint(false);
        document.select("script, style").remove();

        List<String> blocks = renderContainer(document.childNodes(), warnings);
        String markdown = String.join("\n\n", blocks).strip();
        if (pageTitle != null && !pageTitle.isBlank() && !H1_LINE.matcher(markdown).find()) {
            String heading = "# " + escapeInlineText(pageTitle.strip());
            markdown = markdown.isEmpty() ? heading : heading + "\n\n" + markdown;
        }
        return new ConversionResult(markdown, List.copyOf(warnings));
    }

    private List<String> renderContainer(List<Node> nodes, List<String> warnings) {
        List<String> blocks = new ArrayList<>();
        StringBuilder inline = new StringBuilder();
        for (Node node : nodes) {
            if (node instanceof TextNode textNode) {
                appendInline(inline, escapeInlineText(textNode.text()));
            } else if (node instanceof Element element) {
                if (isBlock(element)) {
                    flushInline(blocks, inline);
                    String block = renderBlock(element, warnings);
                    if (!block.isBlank()) {
                        blocks.add(block);
                    }
                } else {
                    appendInline(inline, renderInline(element, warnings));
                }
            }
        }
        flushInline(blocks, inline);
        return blocks;
    }

    private String renderBlock(Element element, List<String> warnings) {
        String tag = tag(element);
        switch (tag) {
            case "h1", "h2", "h3", "h4", "h5", "h6" -> {
                String text = renderInlineChildren(element, warnings);
                int level = tag.charAt(1) - '0';
                return text.isBlank() ? "" : "#".repeat(level) + " " + text;
            }
            case "p" -> {
                String text = renderInlineChildren(element, warnings);
                return text.isBlank() ? "" : escapeParagraph(text);
            }
            case "pre" -> {
                String code = element.wholeText();
                return code.isBlank() ? "" : fencedCode(code, "");
            }
            case "ul", "ol" -> {
                return renderList(element, 0, warnings);
            }
            case "table" -> {
                return renderTable(element, warnings);
            }
            case "blockquote" -> {
                String text = renderInlineChildren(element, warnings);
                return text.isBlank() ? "" : quote(text);
            }
            case "hr" -> {
                return "---";
            }
            case "ac:structured-macro" -> {
                return renderMacro(element, warnings, false);
            }
            case "ac:task-list" -> {
                return renderTaskList(element, 0, warnings);
            }
            case "ac:task" -> {
                return renderTask(element, 0, warnings);
            }
            default -> {
                List<String> blocks = renderContainer(element.childNodes(), warnings);
                return String.join("\n\n", blocks);
            }
        }
    }

    private String renderInline(Element element, List<String> warnings) {
        String tag = tag(element);
        switch (tag) {
            case "strong", "b" -> {
                String text = renderInlineChildren(element, warnings);
                return text.isBlank() ? "" : "**" + text + "**";
            }
            case "em", "i" -> {
                String text = renderInlineChildren(element, warnings);
                return text.isBlank() ? "" : "*" + text + "*";
            }
            case "del", "s", "strike" -> {
                String text = renderInlineChildren(element, warnings);
                return text.isBlank() ? "" : "~~" + text + "~~";
            }
            case "code" -> {
                String text = element.wholeText().strip();
                return text.isEmpty() ? "" : inlineCode(text);
            }
            case "a" -> {
                String text = renderInlineChildren(element, warnings);
                String href = attribute(element, "href");
                if (href.isBlank()) {
                    return text;
                }
                return "[" + (text.isBlank() ? escapeInlineText(href) : text) + "](" + href + ")";
            }
            case "br" -> {
                return "\n";
            }
            case "img" -> {
                String src = attribute(element, "src");
                String alt = attribute(element, "alt");
                return src.isBlank() ? "" : "![" + escapeLinkText(alt.isBlank() ? "图片" : alt) + "](" + src + ")";
            }
            case "ac:image" -> {
                return renderImage(element);
            }
            case "ac:link" -> {
                return renderLink(element, warnings);
            }
            case "ac:structured-macro" -> {
                return renderMacro(element, warnings, true);
            }
            case "ri:page" -> {
                String title = attribute(element, "ri:content-title");
                return escapeInlineText(title.isBlank() ? element.text() : title);
            }
            case "ri:user" -> {
                String username = attribute(element, "ri:username");
                return username.isBlank() ? "" : "@" + escapeInlineText(username);
            }
            case "ri:attachment" -> {
                return escapeInlineText(attribute(element, "ri:filename"));
            }
            case "ri:url" -> {
                return attribute(element, "ri:value");
            }
            default -> {
                return renderInlineChildren(element, warnings);
            }
        }
    }

    private String renderMacro(Element macro, List<String> warnings, boolean inline) {
        String name = attribute(macro, "ac:name").toLowerCase(Locale.ROOT);
        switch (name) {
            case "toc" -> {
                return "";
            }
            case "code" -> {
                String code = macroBodyText(macro, "ac:plain-text-body");
                if (code.isBlank()) {
                    return "";
                }
                return inline ? inlineCode(code.strip()) : fencedCode(code, codeLanguage(macro));
            }
            case "status" -> {
                String title = parameter(macro, "title");
                return title.isBlank() ? "" : "[" + escapeInlineText(title) + "]";
            }
            case "expand" -> {
                Element body = findDescendant(macro, "ac:rich-text-body");
                String text = body == null
                        ? ""
                        : String.join("\n\n", renderContainer(body.childNodes(), warnings));
                return inline ? normalizeInline(text).replace('\n', ' ') : text;
            }
            default -> {
                if (CALLOUT_MACROS.contains(name)) {
                    String body = macroRichBody(macro, warnings);
                    return body.isBlank() ? "" : quote(body);
                }
                String body = macroRichBody(macro, warnings);
                if (!body.isBlank()) {
                    return body;
                }
                String plain = macroBodyText(macro, "ac:plain-text-body");
                if (!plain.isBlank()) {
                    return escapeParagraph(normalizeInline(plain));
                }
                if (!name.isBlank()) {
                    warnings.add("忽略未知宏: " + name);
                }
                return "";
            }
        }
    }

    private String macroRichBody(Element macro, List<String> warnings) {
        Element body = findDescendant(macro, "ac:rich-text-body");
        if (body == null) {
            return "";
        }
        return String.join("\n\n", renderContainer(body.childNodes(), warnings));
    }

    private String macroBodyText(Element macro, String bodyTag) {
        Element body = findDescendant(macro, bodyTag);
        if (body == null) {
            return "";
        }
        String text = body.wholeText();
        return text == null ? "" : text.strip();
    }

    private String codeLanguage(Element macro) {
        String language = parameter(macro, "language");
        if (language.isBlank()) {
            return "";
        }
        return language.matches("[A-Za-z0-9_+#.\\-]+") ? language : "";
    }

    private String parameter(Element macro, String name) {
        for (Element child : macro.children()) {
            if ("ac:parameter".equals(tag(child))
                    && name.equalsIgnoreCase(attribute(child, "ac:name"))) {
                return child.text().strip();
            }
        }
        return "";
    }

    private String renderImage(Element image) {
        String alt = escapeLinkText(defaultIfBlank(attribute(image, "ac:alt"), "图片"));
        Element url = findDescendant(image, "ri:url");
        if (url != null) {
            String value = attribute(url, "ri:value");
            return value.isBlank() ? "[" + alt + "]" : "![" + alt + "](" + value + ")";
        }
        Element attachment = findDescendant(image, "ri:attachment");
        if (attachment != null) {
            String filename = attribute(attachment, "ri:filename");
            return filename.isBlank() ? "[" + alt + "]" : "![" + alt + "](" + filename + ")";
        }
        return "[" + alt + "]";
    }

    private String renderLink(Element link, List<String> warnings) {
        Element linkBody = findDescendant(link, "ac:link-body");
        Element plainBody = findDescendant(link, "ac:plain-text-link-body");
        String text;
        if (linkBody != null) {
            text = renderInlineChildren(linkBody, warnings);
        } else if (plainBody != null) {
            text = escapeInlineText(plainBody.wholeText().strip());
        } else {
            text = renderLinkText(link, warnings);
        }

        Element url = findDescendant(link, "ri:url");
        if (url != null && !attribute(url, "ri:value").isBlank()) {
            return "[" + defaultIfBlank(text, escapeInlineText(attribute(url, "ri:value")))
                    + "](" + attribute(url, "ri:value") + ")";
        }
        Element page = findDescendant(link, "ri:page");
        if (page != null) {
            return defaultIfBlank(text, escapeInlineText(attribute(page, "ri:content-title")));
        }
        Element attachment = findDescendant(link, "ri:attachment");
        if (attachment != null) {
            String filename = attribute(attachment, "ri:filename");
            return defaultIfBlank(text, escapeInlineText(filename));
        }
        Element user = findDescendant(link, "ri:user");
        if (user != null) {
            String username = attribute(user, "ri:username");
            return defaultIfBlank(text, username.isBlank() ? "" : "@" + escapeInlineText(username));
        }
        return text;
    }

    private String renderLinkText(Element link, List<String> warnings) {
        StringBuilder inline = new StringBuilder();
        for (Node node : link.childNodes()) {
            if (node instanceof TextNode textNode) {
                inline.append(escapeInlineText(textNode.text()));
            } else if (node instanceof Element element && !tag(element).startsWith("ri:")) {
                inline.append(renderInline(element, warnings));
            }
        }
        return normalizeInline(inline.toString());
    }

    private String renderList(Element list, int indent, List<String> warnings) {
        boolean ordered = "ol".equals(tag(list));
        StringBuilder result = new StringBuilder();
        int index = 1;
        for (Element item : list.children()) {
            if (!"li".equals(tag(item))) {
                continue;
            }
            StringBuilder inline = new StringBuilder();
            List<Element> nested = new ArrayList<>();
            for (Node node : item.childNodes()) {
                if (node instanceof TextNode textNode) {
                    inline.append(escapeInlineText(textNode.text()));
                } else if (node instanceof Element element) {
                    String childTag = tag(element);
                    if ("ul".equals(childTag) || "ol".equals(childTag) || "ac:task-list".equals(childTag)) {
                        nested.add(element);
                    } else if ("p".equals(childTag)) {
                        inline.append(renderInlineChildren(element, warnings));
                    } else {
                        inline.append(renderInline(element, warnings));
                    }
                }
            }
            String text = normalizeInline(inline.toString()).replace('\n', ' ');
            String prefix = "  ".repeat(indent) + (ordered ? index++ + ". " : "- ");
            if (!result.isEmpty()) {
                result.append('\n');
            }
            result.append(prefix).append(text);
            for (Element child : nested) {
                result.append('\n');
                if ("ac:task-list".equals(tag(child))) {
                    result.append(renderTaskList(child, indent + 1, warnings));
                } else {
                    result.append(renderList(child, indent + 1, warnings));
                }
            }
        }
        return result.toString();
    }

    private String renderTaskList(Element taskList, int indent, List<String> warnings) {
        StringBuilder result = new StringBuilder();
        for (Element task : taskList.children()) {
            if (!"ac:task".equals(tag(task))) {
                continue;
            }
            if (!result.isEmpty()) {
                result.append('\n');
            }
            result.append(renderTask(task, indent, warnings));
        }
        return result.toString();
    }

    private String renderTask(Element task, int indent, List<String> warnings) {
        Element status = findDescendant(task, "ac:task-status");
        boolean complete = status != null && "complete".equalsIgnoreCase(status.text().strip());
        Element body = findDescendant(task, "ac:task-body");
        String text = body == null
                ? ""
                : normalizeInline(String.join(" ", renderContainer(body.childNodes(), warnings))).replace('\n', ' ');
        return "  ".repeat(indent) + "- [" + (complete ? "x" : " ") + "] " + text;
    }

    private String renderTable(Element table, List<String> warnings) {
        List<List<String>> rows = new ArrayList<>();
        int columns = 0;
        for (Element row : table.getElementsByTag("tr")) {
            List<String> cells = new ArrayList<>();
            for (Element cell : row.children()) {
                String cellTag = tag(cell);
                if (!"td".equals(cellTag) && !"th".equals(cellTag)) {
                    continue;
                }
                String text = normalizeInline(renderInlineChildren(cell, warnings))
                        .replace('\n', ' ')
                        .replace("|", "\\|");
                cells.add(text);
            }
            if (!cells.isEmpty()) {
                columns = Math.max(columns, cells.size());
                rows.add(cells);
            }
        }
        if (rows.isEmpty() || columns == 0) {
            return "";
        }
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < rows.size(); i++) {
            List<String> cells = new ArrayList<>(rows.get(i));
            while (cells.size() < columns) {
                cells.add("");
            }
            result.append('|').append(String.join("|", cells)).append("|\n");
            if (i == 0) {
                result.append('|');
                for (int c = 0; c < columns; c++) {
                    result.append(" --- |");
                }
                result.append('\n');
            }
        }
        return result.toString().strip();
    }

    private String renderInlineChildren(Element parent, List<String> warnings) {
        StringBuilder inline = new StringBuilder();
        for (Node node : parent.childNodes()) {
            if (node instanceof TextNode textNode) {
                appendInline(inline, escapeInlineText(textNode.text()));
            } else if (node instanceof Element element) {
                appendInline(inline, renderInline(element, warnings));
            }
        }
        return normalizeInline(inline.toString());
    }

    private void appendInline(StringBuilder inline, String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        inline.append(value);
    }

    private void flushInline(List<String> blocks, StringBuilder inline) {
        String text = normalizeInline(inline.toString());
        inline.setLength(0);
        if (!text.isEmpty()) {
            blocks.add(escapeParagraph(text));
        }
    }

    private boolean isBlock(Element element) {
        return BLOCK_TAGS.contains(tag(element));
    }

    private Element findDescendant(Element root, String targetTag) {
        for (Element element : root.getAllElements()) {
            if (element != root && targetTag.equalsIgnoreCase(element.tagName())) {
                return element;
            }
        }
        return null;
    }

    private String attribute(Element element, String name) {
        String direct = element.attr(name);
        if (!direct.isEmpty()) {
            return direct;
        }
        String local = name.contains(":") ? name.substring(name.indexOf(':') + 1) : name;
        for (Attribute attribute : element.attributes()) {
            String key = attribute.getKey();
            if (key.equalsIgnoreCase(name) || key.equalsIgnoreCase(local)) {
                return attribute.getValue();
            }
        }
        return "";
    }

    private String tag(Element element) {
        return element.tagName().toLowerCase(Locale.ROOT);
    }

    private String normalizeInline(String value) {
        return value.replaceAll("[ \\t\\u000B\\f]+", " ").strip();
    }

    private String escapeParagraph(String text) {
        String[] lines = text.split("\n", -1);
        StringBuilder escaped = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                escaped.append('\n');
            }
            escaped.append(MarkdownEscaper.escapeLineStart(lines[i]));
        }
        return escaped.toString().strip();
    }

    private String quote(String text) {
        return text.lines()
                .map(line -> "> " + line)
                .reduce((left, right) -> left + "\n" + right)
                .orElse("");
    }

    private String fencedCode(String code, String language) {
        String normalized = code.replace("\r\n", "\n").replace('\r', '\n').strip();
        int maxRun = 0;
        int run = 0;
        for (int i = 0; i < normalized.length(); i++) {
            if (normalized.charAt(i) == '`') {
                run++;
                maxRun = Math.max(maxRun, run);
            } else {
                run = 0;
            }
        }
        String fence = "`".repeat(Math.max(3, maxRun + 1));
        return fence + language + "\n" + normalized + "\n" + fence;
    }

    private String inlineCode(String code) {
        String normalized = code.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ');
        int maxRun = 0;
        int run = 0;
        for (int i = 0; i < normalized.length(); i++) {
            if (normalized.charAt(i) == '`') {
                run++;
                maxRun = Math.max(maxRun, run);
            } else {
                run = 0;
            }
        }
        String fence = "`".repeat(Math.max(1, maxRun + 1));
        return fence + normalized + fence;
    }

    private String escapeInlineText(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\")
                .replace("`", "\\`")
                .replace("*", "\\*")
                .replace("_", "\\_")
                .replace("<", "\\<")
                .replace(">", "\\>");
    }

    private String escapeLinkText(String value) {
        return value == null ? "" : value.replace("[", "\\[").replace("]", "\\]");
    }

    private String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    public record ConversionResult(String markdown, List<String> warnings) {
    }
}
