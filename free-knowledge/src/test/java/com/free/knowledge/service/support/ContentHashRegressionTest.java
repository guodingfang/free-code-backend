package com.free.knowledge.service.support;

import com.free.knowledge.config.KnowledgeProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 固定历史 content_hash 公式：拼接顺序、分隔符、默认切块参数任何变化都会让已有文档被当成新版本。
 */
class ContentHashRegressionTest {

    @Test
    void singleMarkdownHashMatchesHistoricalValue() {
        KnowledgeProperties.Chunk chunk = new KnowledgeProperties.Chunk();

        String hash = ContentHash.of("# 需求\n\n正文", "md-v1", chunk);

        assertThat(hash).isEqualTo(
                "4ea6c46e5927512efd94c8e5020c76a09618f96ca649a68ab959306a531cba3a");
    }

    @Test
    void parserVersionChangesHash() {
        KnowledgeProperties.Chunk chunk = new KnowledgeProperties.Chunk();

        assertThat(ContentHash.of("正文", "pdf-v1", chunk))
                .isNotEqualTo(ContentHash.of("正文", "docx-v1", chunk));
    }

    @Test
    void chunkParametersChangeHash() {
        KnowledgeProperties.Chunk chunk = new KnowledgeProperties.Chunk();
        String baseline = ContentHash.of("正文", "md-v1", chunk);

        chunk.setTargetSize(600);

        assertThat(ContentHash.of("正文", "md-v1", chunk)).isNotEqualTo(baseline);
    }
}
