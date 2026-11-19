package com.free.knowledge.service.support;

import com.free.knowledge.model.document.DocumentBlock;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.BulletList;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.ThematicBreak;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.markdown.MarkdownRenderer;
import org.commonmark.renderer.text.TextContentRenderer;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Markdown 解析：commonmark AST → 文档块 + 标题路径。
 * <p>
 * 不手写正则解析 Markdown；表格用 GFM 扩展，列表 / 表格需要保留结构时用
 * MarkdownRenderer 回渲染，其余块取纯文本。标题层级用栈维护完整路径，
 * 供切块与引用展示。
 * <p>
 * OCR 文档在正文里插入 {@code <!-- page:N -->} 页标记：这里按标记把正文切成若干段**分别解析**，
 * 再给每段的块赋 {@code pageNo}。不走「解析后识别 HtmlBlock」的路线 —— 页标记紧贴正文时
 * 会被并进段落内的 inline HTML，不可靠。普通 Markdown 没有标记时只有一段，行为与之前完全一致。
 */
@Component
public class MarkdownParser {

    /** 解析器版本，参与 contentHash；解析规则变化时递增 */
    public static final String PARSER_VERSION = "md-v1";

    private static final Pattern PAGE_MARKER =
            Pattern.compile("^\\s*<!--\\s*page:(\\d{1,6})\\s*-->\\s*$");

    private final Parser parser;
    private final MarkdownRenderer markdownRenderer;
    private final TextContentRenderer textRenderer;

    public MarkdownParser() {
        List<org.commonmark.Extension> extensions = List.of(TablesExtension.create());
        this.parser = Parser.builder().extensions(extensions).build();
        this.markdownRenderer = MarkdownRenderer.builder().extensions(extensions).build();
        this.textRenderer = TextContentRenderer.builder().build();
    }

    public ParseResult parse(String markdown) {
        List<DocumentBlock> blocks = new ArrayList<>();
        List<String> outline = new ArrayList<>();
        // 栈底到栈顶即标题层级路径；用 ArrayDeque 的 last 端做栈顶。
        // 提到循环外：标题层级要跨页延续，不能被分页打断。
        Deque<HeadingEntry> headingStack = new ArrayDeque<>();
        int[] headingCount = {0};

        for (MarkdownSegment segment : splitByPageMarkers(markdown)) {
            Node document = parser.parse(segment.text());
            for (Node node = document.getFirstChild(); node != null; node = node.getNext()) {
                if (node instanceof Heading heading) {
                    int level = heading.getLevel();
                    while (!headingStack.isEmpty() && headingStack.peekLast().level >= level) {
                        headingStack.removeLast();
                    }
                    String text = plainText(heading);
                    if (text.isBlank()) {
                        continue;
                    }
                    headingStack.addLast(new HeadingEntry(level, text));
                    String path = headingPath(headingStack);
                    blocks.add(new DocumentBlock(DocumentBlock.TYPE_HEADING, level, text,
                            path, segment.pageNo()));
                    outline.add(path);
                    headingCount[0]++;
                    continue;
                }

                String type = resolveType(node);
                if (type == null) {
                    continue;
                }
                String text = extractText(node, type);
                if (text == null || text.isBlank()) {
                    continue;
                }
                blocks.add(new DocumentBlock(type, 0, text,
                        currentPath(headingStack), segment.pageNo()));
            }
        }

        return new ParseResult(blocks, outline, headingCount[0]);
    }

    /**
     * 按 {@code <!-- page:N -->} 切段。
     * <p>
     * 没有标记时返回单段且 pageNo 为 null；标记出现在开头前的正文归到"无页码"段，
     * 这样即使 OCR 输出不完整也不会丢内容。
     */
    List<MarkdownSegment> splitByPageMarkers(String markdown) {
        String text = markdown == null ? "" : markdown;
        List<MarkdownSegment> segments = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        Integer currentPage = null;

        for (String line : text.split("\\R", -1)) {
            Matcher matcher = PAGE_MARKER.matcher(line);
            if (matcher.matches()) {
                flushSegment(segments, current, currentPage);
                currentPage = Integer.parseInt(matcher.group(1));
                continue;
            }
            current.append(line).append('\n');
        }
        flushSegment(segments, current, currentPage);

        if (segments.isEmpty()) {
            // 全空输入也要走一次解析，保持"空白 Markdown → 空 blocks"的既有语义
            segments.add(new MarkdownSegment("", null));
        }
        return segments;
    }

    private void flushSegment(List<MarkdownSegment> segments, StringBuilder buffer, Integer pageNo) {
        String value = buffer.toString();
        buffer.setLength(0);
        if (value.isBlank()) {
            return;
        }
        segments.add(new MarkdownSegment(value, pageNo));
    }

    private String resolveType(Node node) {
        if (node instanceof TableBlock) {
            return DocumentBlock.TYPE_TABLE;
        }
        if (node instanceof BulletList || node instanceof OrderedList) {
            return DocumentBlock.TYPE_LIST;
        }
        if (node instanceof FencedCodeBlock || node instanceof IndentedCodeBlock) {
            return DocumentBlock.TYPE_CODE;
        }
        if (node instanceof Paragraph || node instanceof BlockQuote) {
            return DocumentBlock.TYPE_PARAGRAPH;
        }
        if (node instanceof HtmlBlock) {
            return DocumentBlock.TYPE_PARAGRAPH;
        }
        if (node instanceof ThematicBreak) {
            return null;
        }
        return DocumentBlock.TYPE_PARAGRAPH;
    }

    private String extractText(Node node, String type) {
        if (DocumentBlock.TYPE_TABLE.equals(type) || DocumentBlock.TYPE_LIST.equals(type)) {
            // 回渲染成 Markdown，保留表格行列 / 列表层级；切表格时还要用到表头
            return markdownRenderer.render(node).trim();
        }
        if (node instanceof FencedCodeBlock code) {
            return code.getLiteral();
        }
        if (node instanceof IndentedCodeBlock code) {
            return code.getLiteral();
        }
        if (node instanceof HtmlBlock html) {
            return html.getLiteral();
        }
        return plainText(node);
    }

    private String plainText(Node node) {
        return textRenderer.render(node).trim();
    }

    private String currentPath(Deque<HeadingEntry> headingStack) {
        return headingPath(headingStack);
    }

    private String headingPath(Deque<HeadingEntry> headingStack) {
        return headingStack.stream()
                .map(entry -> entry.text)
                .collect(Collectors.joining(" > "));
    }

    private record HeadingEntry(int level, String text) {
    }

    /** 一段正文及其页码；无页标记时 pageNo 为 null */
    record MarkdownSegment(String text, Integer pageNo) {
    }

    public record ParseResult(List<DocumentBlock> blocks, List<String> outline, int headingCount) {
    }
}
