package com.free.knowledge.parser.confluence;

import com.free.knowledge.parser.confluence.ConfluenceStorageConverter.ConversionResult;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ConfluenceStorageConverterTest {

    private final ConfluenceStorageConverter converter = new ConfluenceStorageConverter();

    @Test
    void convertsHeadingsParagraphsAndInlineMarks() {
        String xhtml = "<h2>需求</h2><p>这是<strong>重点</strong>与<em>强调</em>内容。</p>"
                + "<p><code>code()</code> 调用。</p>";

        ConversionResult result = converter.convert(xhtml, null);

        assertThat(result.markdown()).contains("## 需求");
        assertThat(result.markdown()).contains("这是**重点**与*强调*内容。");
        assertThat(result.markdown()).contains("`code()` 调用。");
        assertThat(result.warnings()).isEmpty();
    }

    @Test
    void prependsPageTitleOnlyWhenNoH1() {
        assertThat(converter.convert("<p>正文</p>", "页面标题").markdown())
                .isEqualTo("# 页面标题\n\n正文");
        assertThat(converter.convert("<h1>已有标题</h1><p>正文</p>", "页面标题").markdown())
                .isEqualTo("# 已有标题\n\n正文");
    }

    @Test
    void convertsNestedLists() {
        String xhtml = "<ul><li>一</li><li>二<ul><li>子项</li></ul></li></ul>";

        assertThat(converter.convert(xhtml, null).markdown())
                .isEqualTo("- 一\n- 二\n  - 子项");
    }

    @Test
    void convertsOrderedListsWithNumbers() {
        String xhtml = "<ol><li>第一</li><li>第二</li></ol>";

        assertThat(converter.convert(xhtml, null).markdown())
                .isEqualTo("1. 第一\n2. 第二");
    }

    @Test
    void convertsTablesToGfmAndEscapesPipes() {
        String xhtml = "<table><tr><th>字段</th><th>说明</th></tr>"
                + "<tr><td>a|b</td><td>值</td></tr></table>";

        assertThat(converter.convert(xhtml, null).markdown())
                .isEqualTo("|字段|说明|\n| --- | --- |\n|a\\|b|值|");
    }

    @Test
    void convertsCodeMacroWithLanguage() {
        String xhtml = "<ac:structured-macro ac:name=\"code\">"
                + "<ac:parameter ac:name=\"language\">java</ac:parameter>"
                + "<ac:plain-text-body><![CDATA[System.out.println(\"hi\");]]></ac:plain-text-body>"
                + "</ac:structured-macro>";

        String markdown = converter.convert(xhtml, null).markdown();

        assertThat(markdown).isEqualTo("```java\nSystem.out.println(\"hi\");\n```");
    }

    @Test
    void codeFenceGrowsPastBacktickRuns() {
        String xhtml = "<ac:structured-macro ac:name=\"code\">"
                + "<ac:plain-text-body><![CDATA[``` inner]]></ac:plain-text-body>"
                + "</ac:structured-macro>";

        String markdown = converter.convert(xhtml, null).markdown();

        assertThat(markdown).startsWith("````\n");
    }

    @Test
    void skipsTocAndRendersExpand() {
        String xhtml = "<ac:structured-macro ac:name=\"toc\"/>"
                + "<ac:structured-macro ac:name=\"expand\"><ac:rich-text-body>"
                + "<p>展开内容</p></ac:rich-text-body></ac:structured-macro>";

        ConversionResult result = converter.convert(xhtml, null);

        assertThat(result.markdown()).isEqualTo("展开内容");
    }

    @Test
    void convertsCalloutMacroToBlockquote() {
        String xhtml = "<ac:structured-macro ac:name=\"warning\"><ac:rich-text-body>"
                + "<p>注意风险</p></ac:rich-text-body></ac:structured-macro>";

        assertThat(converter.convert(xhtml, null).markdown()).isEqualTo("> 注意风险");
    }

    @Test
    void convertsImagesAndLinks() {
        String xhtml = "<p><ac:image ac:alt=\"架构图\"><ri:url ri:value=\"https://example.com/a.png\"/>"
                + "</ac:image></p>"
                + "<p><ac:link><ri:page ri:content-title=\"目标页\"/>"
                + "<ac:link-body>目标页</ac:link-body></ac:link></p>"
                + "<p><ac:link><ri:user ri:username=\"zhangsan\"/>"
                + "<ac:plain-text-link-body><![CDATA[张三]]></ac:plain-text-link-body></ac:link></p>";

        String markdown = converter.convert(xhtml, null).markdown();

        assertThat(markdown).contains("![架构图](https://example.com/a.png)");
        assertThat(markdown).contains("目标页");
        assertThat(markdown).contains("张三");
    }

    @Test
    void rendersTaskList() {
        String xhtml = "<ac:task-list>"
                + "<ac:task><ac:task-status>complete</ac:task-status><ac:task-body>已完成</ac:task-body></ac:task>"
                + "<ac:task><ac:task-status>incomplete</ac:task-status><ac:task-body>未完成</ac:task-body></ac:task>"
                + "</ac:task-list>";

        assertThat(converter.convert(xhtml, null).markdown())
                .isEqualTo("- [x] 已完成\n- [ ] 未完成");
    }

    @Test
    void unknownMacroFallsBackToBodyOrWarns() {
        String body = "<ac:structured-macro ac:name=\"unknown\"><ac:rich-text-body>"
                + "<p>正文</p></ac:rich-text-body></ac:structured-macro>";
        assertThat(converter.convert(body, null).markdown()).isEqualTo("正文");

        String empty = "<ac:structured-macro ac:name=\"unknown\"/>";
        ConversionResult result = converter.convert(empty, null);
        assertThat(result.markdown()).isEmpty();
        assertThat(result.warnings()).containsExactly("忽略未知宏: unknown");
    }

    @Test
    void dropsScriptsAndComments() {
        String xhtml = "<p>正文</p><script>alert(1)</script><!-- 注释 -->";

        assertThat(converter.convert(xhtml, null).markdown()).isEqualTo("正文");
    }
}
