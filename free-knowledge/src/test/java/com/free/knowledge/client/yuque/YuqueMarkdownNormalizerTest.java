package com.free.knowledge.client.yuque;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class YuqueMarkdownNormalizerTest {

    private final YuqueMarkdownNormalizer normalizer = new YuqueMarkdownNormalizer();

    @Test
    void stripsInlineFontTagsFromHeadings() {
        String raw = "# 1 <font style=\"color:#000000;\">概述</font>\n\n"
                + "## 1.1 <font style=\"color:rgb(0, 0, 0);\">产品概述及目标</font>";

        String result = normalizer.normalize(raw);

        assertThat(result).isEqualTo("# 1 概述\n\n## 1.1 产品概述及目标");
        assertThat(result).doesNotContain("<font").doesNotContain("</font>");
    }

    @Test
    void keepsTableStructureWhenCellContainsLineBreak() {
        String raw = "| 模块 | 说明 |\n| --- | --- |\n"
                + "| <font style=\"color:#000;\">发电</font> | 原始功率预测<br/>申报功率预测 |";

        String result = normalizer.normalize(raw);

        // <br/> 在表格行里必须降级成空格，否则一行会被拆成两行、表格结构失效
        assertThat(result).contains("| 发电 | 原始功率预测 申报功率预测 |");
        assertThat(result.lines().count()).isEqualTo(3);
    }

    @Test
    void convertsLineBreakToNewlineOutsideTables() {
        String result = normalizer.normalize("第一行<br/>第二行<br/>第三行");
        assertThat(result).isEqualTo("第一行\n第二行\n第三行");
    }

    @Test
    void convertsCalloutBlocksToBlockquote() {
        String raw = ":::info\n有三个模板：常规模板、原始功率预测模板、关口表数据模板\n:::\n\n正文";

        String result = normalizer.normalize(raw);

        assertThat(result).contains("> 有三个模板");
        assertThat(result).contains("正文");
        assertThat(result).doesNotContain(":::info").doesNotContain(":::");
    }

    @Test
    void stripsCalloutMarkersInsideTableCell() {
        // 「新能源数据源」里 :::info 直接被写进了表格单元格
        String raw = "| 字段 | 说明 |\n| --- | --- |\n"
                + "| 96时段 | :::info 同一公司下多个场站是一份数据<br/>::: |";

        String result = normalizer.normalize(raw);

        assertThat(result).doesNotContain(":::info").doesNotContain(":::");
        assertThat(result).contains("同一公司下多个场站是一份数据");
    }

    @Test
    void decodesHtmlEntities() {
        String result = normalizer.normalize("A&nbsp;B &lt;x&gt; &quot;q&quot; &amp; R&amp;D");
        assertThat(result).isEqualTo("A B <x> \"q\" & R&D");
    }

    @Test
    void preservesImageLinksWithoutTouchingThem() {
        String raw = "![画板](https://cdn.nlark.com/yuque/0/2025/jpeg/35420554/1750322035880-abc.jpeg)";
        assertThat(normalizer.normalize(raw)).isEqualTo(raw);
    }

    @Test
    void normalizationIsIdempotent() {
        String raw = "# 1 <font style=\"color:#000;\">概述</font>\n\n"
                + ":::info\n说明\n:::\n\n| a | b |\n| --- | --- |\n| <u>x</u> | y<br/>z |\n\n"
                + "尾巴&nbsp;文字";

        String once = normalizer.normalize(raw);
        String twice = normalizer.normalize(once);

        assertThat(twice).isEqualTo(once);
    }

    @Test
    void collapsesExcessiveBlankLines() {
        String result = normalizer.normalize("A\n\n\n\n\nB");
        assertThat(result).isEqualTo("A\n\nB");
    }

    @Test
    void normalizesWindowsLineEndings() {
        assertThat(normalizer.normalize("A\r\nB")).isEqualTo("A\nB");
    }

    @Test
    void handlesNullAndBlankInput() {
        assertThat(normalizer.normalize(null)).isEmpty();
        assertThat(normalizer.normalize("   ")).isEmpty();
    }

    @Test
    void doesNotStripAngleBracketsThatAreNotKnownTags() {
        // 正文里出现 <T> 这类泛型写法不能被当成标签删掉
        String result = normalizer.normalize("泛型 List<T> 与 Map<K, V>");
        assertThat(result).isEqualTo("泛型 List<T> 与 Map<K, V>");
    }

    @Test
    void hasTextRejectsImageOnlyContent() {
        assertThat(normalizer.hasText("")).isFalse();
        assertThat(normalizer.hasText("![画板](https://example.com/a.png)")).isFalse();
        assertThat(normalizer.hasText("有正文")).isTrue();
        // 标题文字算正文：只有标题的文档说明它讲什么，不该被静默跳过
        assertThat(normalizer.hasText("# 标题")).isTrue();
    }
}
