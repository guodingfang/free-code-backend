package com.free.knowledge.service.support;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SearchSnippetHighlighterTest {

    @Test
    void truncatesLongTextAndKeepsOneLine() {
        String text = "第一段\n第二段 " + "内容".repeat(200);
        String snippet = SearchSnippetHighlighter.snippet(text);

        assertThat(snippet).doesNotContain("\n");
        assertThat(snippet).endsWith("…");
    }

    @Test
    void findsChineseGramHighlights() {
        List<String> highlights = SearchSnippetHighlighter.highlights(
                "本月售电量同比增长，售电量数据来自指标。", "售电量增长");

        assertThat(highlights).contains("售电量", "增长");
        assertThat(highlights).hasSizeLessThanOrEqualTo(10);
    }

    @Test
    void handlesEmptyInput() {
        assertThat(SearchSnippetHighlighter.snippet(null)).isEmpty();
        assertThat(SearchSnippetHighlighter.highlights("", "x")).isEmpty();
        assertThat(SearchSnippetHighlighter.highlights("abc", "")).isEmpty();
    }
}
