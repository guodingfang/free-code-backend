package com.free.knowledge.service.support;

import com.free.knowledge.config.KnowledgeProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MarkdownChunkerTest {

    private MarkdownParser parser;
    private KnowledgeProperties properties;
    private MarkdownChunker chunker;

    @BeforeEach
    void setUp() {
        parser = new MarkdownParser();
        properties = new KnowledgeProperties();
        properties.getChunk().setMaxSize(200);
        properties.getChunk().setMinSize(0);
        properties.getChunk().setOverlap(0);
        properties.getChunk().setMaxChunkChars(10_000);
        chunker = new MarkdownChunker(properties, new ChunkTypeClassifier());
    }

    @Test
    void chunksByHeadingSectionAndNumbersSequentially() {
        String markdown = """
                # 需求

                ## 1. 背景

                背景正文。

                ## 2. 指标口径

                口径正文。
                """;
        MarkdownParser.ParseResult parsed = parser.parse(markdown);

        List<MarkdownChunker.ChunkDraft> drafts = chunker.chunk("需求", parsed.blocks());

        assertThat(drafts).hasSize(2);
        assertThat(drafts).extracting(MarkdownChunker.ChunkDraft::chunkNo).containsExactly(1, 2);
        assertThat(drafts.get(0).headingPath()).isEqualTo("需求 > 1. 背景");
        assertThat(drafts.get(1).headingPath()).isEqualTo("需求 > 2. 指标口径");
        assertThat(drafts.get(0).chunkType()).isEqualTo(KnowledgeConstants.CHUNK_REQUIREMENT);
        assertThat(drafts.get(1).chunkType()).isEqualTo(KnowledgeConstants.CHUNK_METRIC_DEF);
    }

    @Test
    void splitsLongTextIntoWindowsWithinLimit() {
        String paragraph = "贷款余额按月末口径统计，用于衡量中长期贷款规模。".repeat(40);
        String markdown = "# 背景\n\n" + paragraph;
        MarkdownParser.ParseResult parsed = parser.parse(markdown);

        List<MarkdownChunker.ChunkDraft> drafts = chunker.chunk("需求", parsed.blocks());

        assertThat(drafts).hasSizeGreaterThan(1);
        assertThat(drafts).allSatisfy(draft -> assertThat(draft.text().length()).isLessThanOrEqualTo(200));
        assertThat(drafts).allSatisfy(draft -> assertThat(draft.text()).isNotBlank());
    }

    @Test
    void splitsLongTableAndRepeatsHeader() {
        StringBuilder table = new StringBuilder("| 指标编码 | 名称 |\n| --- | --- |\n");
        for (int i = 1; i <= 30; i++) {
            table.append("| M").append(String.format("%03d", i)).append(" | 指标").append(i).append(" |\n");
        }
        MarkdownParser.ParseResult parsed = parser.parse("# 指标口径\n\n" + table);
        properties.getChunk().setMaxSize(120);

        List<MarkdownChunker.ChunkDraft> drafts = chunker.chunk("需求", parsed.blocks());

        assertThat(drafts).hasSizeGreaterThan(1);
        assertThat(drafts).allSatisfy(draft -> assertThat(draft.chunkType())
                .isEqualTo(KnowledgeConstants.CHUNK_TABLE));
        assertThat(drafts).allSatisfy(draft -> assertThat(draft.text())
                .startsWith("|指标编码|名称|"));
    }

    @Test
    void appliesHardCharacterLimit() {
        properties.getChunk().setMaxChunkChars(50);
        String markdown = "# 背景\n\n" + "很长的正文内容。".repeat(50);
        MarkdownParser.ParseResult parsed = parser.parse(markdown);

        List<MarkdownChunker.ChunkDraft> drafts = chunker.chunk("需求", parsed.blocks());

        assertThat(drafts).isNotEmpty();
        assertThat(drafts).allSatisfy(draft -> assertThat(draft.text().length()).isLessThanOrEqualTo(50));
    }
}
