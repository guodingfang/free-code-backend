package com.free.knowledge.service.support;

import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.util.HashUtils;

/**
 * 文档内容幂等 hash。
 * <p>
 * ⚠️ 拼接顺序与分隔符必须与历史实现保持逐字节一致：已有文档的 content_hash
 * 依赖它做重复导入判定，任何变化都会让同一份内容被当成新版本。
 * parserVersion 由具体解析器提供（md-v1 / pdf-v1 / docx-v1 / ...）。
 */
public final class ContentHash {

    private ContentHash() {
    }

    public static String of(String markdown, String parserVersion, KnowledgeProperties.Chunk chunk) {
        String input = markdown
                + "|parser=" + parserVersion
                + "|chunker=" + MarkdownChunker.CHUNKER_VERSION
                + "|target=" + chunk.getTargetSize()
                + "|max=" + chunk.getMaxSize()
                + "|min=" + chunk.getMinSize()
                + "|overlap=" + chunk.getOverlap();
        return HashUtils.sha256(input);
    }
}
