package com.free.knowledge.service.support;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 检索结果的纯文本摘要与高亮词提取。
 * <p>
 * 只返回文本片段和命中的词，不生成 HTML，避免前端把富文本当作可信内容。
 */
public final class SearchSnippetHighlighter {

    private static final int SNIPPET_CHARS = 300;
    private static final int MAX_HIGHLIGHTS = 10;

    private SearchSnippetHighlighter() {
    }

    public static String snippet(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= SNIPPET_CHARS
                ? oneLine
                : oneLine.substring(0, SNIPPET_CHARS) + "…";
    }

    /**
     * 在纯文本 snippet 中找出查询词。中文整句通常不会连续命中，
     * 因此先按空白/标点切词，再用查询串的 2–4 字子串兜底。
     */
    public static List<String> highlights(String snippet, String query) {
        if (snippet == null || snippet.isEmpty() || query == null || query.isBlank()) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String token : query.trim().split("[\\s,，、;；。.!！?？]+")) {
            addHighlight(result, snippet, token);
        }
        int maxGram = Math.min(4, query.length());
        for (int len = maxGram; len >= 2 && result.size() < MAX_HIGHLIGHTS; len--) {
            for (int i = 0; i + len <= query.length() && result.size() < MAX_HIGHLIGHTS; i++) {
                addHighlight(result, snippet, query.substring(i, i + len));
            }
        }
        return new ArrayList<>(result);
    }

    private static void addHighlight(LinkedHashSet<String> result, String snippet, String term) {
        if (result.size() >= MAX_HIGHLIGHTS) {
            return;
        }
        if (term != null && term.length() >= 2 && snippet.contains(term)) {
            result.add(term);
        }
    }
}
