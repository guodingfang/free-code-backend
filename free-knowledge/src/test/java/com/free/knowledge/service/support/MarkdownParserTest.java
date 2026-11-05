package com.free.knowledge.service.support;

import com.free.knowledge.model.document.DocumentBlock;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MarkdownParserTest {

    private final MarkdownParser parser = new MarkdownParser();

    @Test
    void buildsHeadingPathAndOutline() {
        String markdown = """
                # 需求

                ## 1. 背景

                正文一。

                ### 1.1 指标

                口径说明。
                """;

        MarkdownParser.ParseResult result = parser.parse(markdown);

        assertThat(result.headingCount()).isEqualTo(3);
        assertThat(result.outline()).containsExactly(
                "需求", "需求 > 1. 背景", "需求 > 1. 背景 > 1.1 指标");
        List<DocumentBlock> headings = result.blocks().stream()
                .filter(DocumentBlock::isHeading)
                .toList();
        assertThat(headings).extracting(DocumentBlock::getLevel).containsExactly(1, 2, 3);
        assertThat(headings.get(2).getHeadingPath())
                .isEqualTo("需求 > 1. 背景 > 1.1 指标");
    }

    @Test
    void keepsNonHeadingBlockTypesAndSectionPath() {
        String markdown = """
                # 需求

                段落正文。

                | 指标 | 值 |
                | --- | --- |
                | M001 | 10 |

                - 条目一
                - 条目二

                ```java
                int a = 1;
                ```

                ## 指标口径

                正文二。
                """;

        MarkdownParser.ParseResult result = parser.parse(markdown);

        List<DocumentBlock> blocks = result.blocks().stream()
                .filter(block -> !block.isHeading())
                .toList();
        assertThat(blocks).extracting(DocumentBlock::getType)
                .containsExactly(DocumentBlock.TYPE_PARAGRAPH, DocumentBlock.TYPE_TABLE,
                        DocumentBlock.TYPE_LIST, DocumentBlock.TYPE_CODE, DocumentBlock.TYPE_PARAGRAPH);
        assertThat(blocks.get(0).getHeadingPath()).isEqualTo("需求");
        assertThat(blocks.get(1).getText()).contains("M001");
        assertThat(blocks.get(2).getText()).contains("条目一", "条目二");
        assertThat(blocks.get(3).getText()).contains("int a = 1;");
        assertThat(blocks.get(4).getHeadingPath()).isEqualTo("需求 > 指标口径");
    }

    @Test
    void ignoresEmptyInput() {
        MarkdownParser.ParseResult result = parser.parse("");

        assertThat(result.blocks()).isEmpty();
        assertThat(result.outline()).isEmpty();
        assertThat(result.headingCount()).isZero();
    }
}
