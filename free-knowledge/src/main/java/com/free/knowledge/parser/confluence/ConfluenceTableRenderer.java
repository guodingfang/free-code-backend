package com.free.knowledge.parser.confluence;

import org.jsoup.nodes.Element;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Confluence 表格 → Markdown 表格。
 */
public final class ConfluenceTableRenderer {

    private ConfluenceTableRenderer() {
    }

    public static String render(Element table,
                                Function<Element, String> inlineChildren,
                                Function<String, String> normalize) {
        List<List<String>> rows = new ArrayList<>();
        int columns = 0;
        for (Element row : table.getElementsByTag("tr")) {
            List<String> cells = new ArrayList<>();
            for (Element cell : row.children()) {
                String cellTag = cell.tagName().toLowerCase();
                if (!"td".equals(cellTag) && !"th".equals(cellTag)) {
                    continue;
                }
                String text = normalize.apply(inlineChildren.apply(cell))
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
}
