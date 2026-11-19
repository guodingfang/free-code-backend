package com.free.knowledge.service.support;

import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.service.support.MarkdownChunker.ChunkDraft;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 切块页码：每个切块带精确的页区间，跨页处断开。
 */
class MarkdownChunkerPageTest {

    private MarkdownParser parser;
    private MarkdownChunker chunker;

    @BeforeEach
    void setUp() {
        parser = new MarkdownParser();
        KnowledgeProperties properties = new KnowledgeProperties();
        properties.getChunk().setMaxSize(200);
        properties.getChunk().setMinSize(0);
        properties.getChunk().setOverlap(0);
        properties.getChunk().setMaxChunkChars(10_000);
        chunker = new MarkdownChunker(properties, new ChunkTypeClassifier());
    }

    @Test
    void splitsAtPageBoundariesAndKeepsExactRange() {
        String markdown = """
                <!-- page:1 -->

                第一页内容。

                <!-- page:2 -->

                第二页内容。

                <!-- page:3 -->

                第三页内容。
                """;

        List<ChunkDraft> drafts = chunker.chunk("扫描件", parser.parse(markdown).blocks());

        assertThat(drafts).hasSize(3);
        assertThat(drafts).extracting(ChunkDraft::pageStart).containsExactly(1, 2, 3);
        assertThat(drafts).extracting(ChunkDraft::pageEnd).containsExactly(1, 2, 3);
        assertThat(drafts.get(0).text()).isEqualTo("第一页内容。");
        assertThat(drafts.get(2).text()).isEqualTo("第三页内容。");
    }

    @Test
    void samePageContentStaysInOneChunk() {
        String markdown = """
                <!-- page:7 -->

                第一段。

                第二段。

                第三段。
                """;

        List<ChunkDraft> drafts = chunker.chunk("扫描件", parser.parse(markdown).blocks());

        assertThat(drafts).hasSize(1);
        assertThat(drafts.get(0).pageStart()).isEqualTo(7);
        assertThat(drafts.get(0).pageEnd()).isEqualTo(7);
        assertThat(drafts.get(0).text()).contains("第一段").contains("第三段");
    }

    @Test
    void plainMarkdownHasNullPageRange() {
        List<ChunkDraft> drafts = chunker.chunk("需求",
                parser.parse("# 标题\n\n正文内容。").blocks());

        assertThat(drafts).hasSize(1);
        assertThat(drafts.get(0).pageStart()).isNull();
        assertThat(drafts.get(0).pageEnd()).isNull();
    }

    @Test
    void tableChunkCarriesItsPage() {
        String markdown = """
                <!-- page:4 -->

                | 指标 | 单位 |
                | --- | --- |
                | 合约电量 | MWh |
                """;

        List<ChunkDraft> drafts = chunker.chunk("扫描件", parser.parse(markdown).blocks());

        assertThat(drafts).hasSize(1);
        assertThat(drafts.get(0).chunkType()).isEqualTo("table");
        assertThat(drafts.get(0).pageStart()).isEqualTo(4);
        assertThat(drafts.get(0).pageEnd()).isEqualTo(4);
    }
}
