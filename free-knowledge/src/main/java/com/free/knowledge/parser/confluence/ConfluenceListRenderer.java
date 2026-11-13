package com.free.knowledge.parser.confluence;

import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.util.ArrayList;
import java.util.List;

/**
 * Confluence 有序/无序列表 → Markdown 列表。
 * <p>
 * 嵌套列表递归处理；task-list 交给调用方，避免和 Confluence 任务宏耦合。
 */
public final class ConfluenceListRenderer {

    private ConfluenceListRenderer() {
    }

    public interface Delegate {
        String tag(Element element);

        String escapeInlineText(String text);

        String renderInline(Element element, List<String> warnings);

        String renderInlineChildren(Element element, List<String> warnings);

        String normalizeInline(String value);

        String renderTaskList(Element taskList, int indent, List<String> warnings);
    }

    public static String render(Element list, int indent, List<String> warnings, Delegate delegate) {
        boolean ordered = "ol".equals(delegate.tag(list));
        StringBuilder result = new StringBuilder();
        int index = 1;
        for (Element item : list.children()) {
            if (!"li".equals(delegate.tag(item))) {
                continue;
            }
            StringBuilder inline = new StringBuilder();
            List<Element> nested = new ArrayList<>();
            for (Node node : item.childNodes()) {
                if (node instanceof TextNode textNode) {
                    inline.append(delegate.escapeInlineText(textNode.text()));
                } else if (node instanceof Element element) {
                    String childTag = delegate.tag(element);
                    if ("ul".equals(childTag) || "ol".equals(childTag)
                            || "ac:task-list".equals(childTag)) {
                        nested.add(element);
                    } else if ("p".equals(childTag)) {
                        inline.append(delegate.renderInlineChildren(element, warnings));
                    } else {
                        inline.append(delegate.renderInline(element, warnings));
                    }
                }
            }
            String text = delegate.normalizeInline(inline.toString()).replace('\n', ' ');
            String prefix = "  ".repeat(indent) + (ordered ? index++ + ". " : "- ");
            if (!result.isEmpty()) {
                result.append('\n');
            }
            result.append(prefix).append(text);
            for (Element child : nested) {
                result.append('\n');
                if ("ac:task-list".equals(delegate.tag(child))) {
                    result.append(delegate.renderTaskList(child, indent + 1, warnings));
                } else {
                    result.append(render(child, indent + 1, warnings, delegate));
                }
            }
        }
        return result.toString();
    }
}
