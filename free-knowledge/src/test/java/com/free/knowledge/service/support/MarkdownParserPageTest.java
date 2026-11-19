package com.free.knowledge.service.support;

import com.free.knowledge.model.document.DocumentBlock;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 页标记解析：{@code <!-- page:N -->} 切段后给块赋 pageNo，普通 Markdown 不受影响。
 */
class MarkdownParserPageTest {

    private final MarkdownParser parser = new MarkdownParser();

    @Test
    void assignsPageNumbersFromMarkers() {
        String markdown = """
                <!-- page:1 -->

                # 需求说明

                第一页正文。

                <!-- page:3 -->

                第三页正文。
                """;

        MarkdownParser.ParseResult result = parser.parse(markdown);

        assertThat(result.blocks()).hasSize(3);
        assertThat(result.blocks().get(0).isHeading()).isTrue();
        assertThat(result.blocks().get(0).getPageNo()).isEqualTo(1);
        assertThat(result.blocks().get(1).getText()).isEqualTo("第一页正文。");
        assertThat(result.blocks().get(1).getPageNo()).isEqualTo(1);
        assertThat(result.blocks().get(2).getText()).isEqualTo("第三页正文。");
        assertThat(result.blocks().get(2).getPageNo()).isEqualTo(3);
    }

    @Test
    void keepsHeadingPathAcrossPages() {
        String markdown = """
                <!-- page:1 -->

                # 一级

                <!-- page:2 -->

                ## 二级

                <!-- page:3 -->

                正文。
                """;

        MarkdownParser.ParseResult result = parser.parse(markdown);

        DocumentBlock last = result.blocks().get(result.blocks().size() - 1);
        assertThat(last.isHeading()).isFalse();
        assertThat(last.getPageNo()).isEqualTo(3);
        // 标题层级跨页延续，正文仍挂在完整路径下
        assertThat(last.getHeadingPath()).isEqualTo("一级 > 二级");
    }

    @Test
    void contentBeforeFirstMarkerHasNoPage() {
        MarkdownParser.ParseResult result = parser.parse("""
                前言。

                <!-- page:2 -->

                第二页。
                """);

        assertThat(result.blocks()).hasSize(2);
        assertThat(result.blocks().get(0).getPageNo()).isNull();
        assertThat(result.blocks().get(1).getPageNo()).isEqualTo(2);
    }

    @Test
    void plainMarkdownHasNoPageNumbers() {
        MarkdownParser.ParseResult result = parser.parse("# 标题\n\n正文");

        assertThat(result.blocks()).hasSize(2);
        assertThat(result.blocks()).allSatisfy(block -> assertThat(block.getPageNo()).isNull());
    }

    @Test
    void markerInsideParagraphIsNotTreatedAsText() {
        // 标记前后没有空行也要生效：分割按行做，不依赖 commonmark 的 HTML 块判定
        MarkdownParser.ParseResult result = parser.parse("""
                <!-- page:1 -->
                第一行
                <!-- page:2 -->
                第二行
                """);

        assertThat(result.blocks()).hasSize(2);
        assertThat(result.blocks().get(0).getText()).contains("第一行");
        assertThat(result.blocks().get(0).getPageNo()).isEqualTo(1);
        assertThat(result.blocks().get(1).getText()).contains("第二行");
        assertThat(result.blocks().get(1).getPageNo()).isEqualTo(2);
    }

    @Test
    void blankInputProducesNoBlocks() {
        assertThat(parser.parse("").blocks()).isEmpty();
        assertThat(parser.parse(null).blocks()).isEmpty();
        assertThat(parser.parse("<!-- page:1 -->").blocks()).isEmpty();
    }

    @Test
    void tableAndListKeepPageNumber() {
        String markdown = """
                <!-- page:5 -->

                | 指标 | 单位 |
                | --- | --- |
                | 合约电量 | MWh |

                <!-- page:6 -->

                - 第一条
                - 第二条
                """;

        MarkdownParser.ParseResult result = parser.parse(markdown);

        List<DocumentBlock> blocks = result.blocks();
        assertThat(blocks).hasSize(2);
        assertThat(blocks.get(0).getType()).isEqualTo(DocumentBlock.TYPE_TABLE);
        assertThat(blocks.get(0).getPageNo()).isEqualTo(5);
        assertThat(blocks.get(1).getType()).isEqualTo(DocumentBlock.TYPE_LIST);
        assertThat(blocks.get(1).getPageNo()).isEqualTo(6);
    }
}
