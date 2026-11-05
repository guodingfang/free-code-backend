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
import java.util.stream.Collectors;

/**
 * Markdown 解析：commonmark AST → 文档块 + 标题路径。
 * <p>
 * 不手写正则解析 Markdown；表格用 GFM 扩展，列表 / 表格需要保留结构时用
 * MarkdownRenderer 回渲染，其余块取纯文本。标题层级用栈维护完整路径，
 * 供切块与引用展示。
 */
@Component
public class MarkdownParser {

    /** 解析器版本，参与 contentHash；解析规则变化时递增 */
    public static final String PARSER_VERSION = "md-v1";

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
        Node document = parser.parse(markdown == null ? "" : markdown);
        List<DocumentBlock> blocks = new ArrayList<>();
        List<String> outline = new ArrayList<>();
        // 栈底到栈顶即标题层级路径；用 ArrayDeque 的 last 端做栈顶
        Deque<HeadingEntry> headingStack = new ArrayDeque<>();
        int headingCount = 0;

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
                String path = headingStack.stream()
                        .map(entry -> entry.text)
                        .collect(Collectors.joining(" > "));
                blocks.add(new DocumentBlock(DocumentBlock.TYPE_HEADING, level, text, path));
                outline.add(path);
                headingCount++;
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
            blocks.add(new DocumentBlock(type, 0, text, currentPath(headingStack)));
        }

        return new ParseResult(blocks, outline, headingCount);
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
        return headingStack.stream()
                .map(entry -> entry.text)
                .collect(Collectors.joining(" > "));
    }

    private record HeadingEntry(int level, String text) {
    }

    public record ParseResult(List<DocumentBlock> blocks, List<String> outline, int headingCount) {
    }
}
