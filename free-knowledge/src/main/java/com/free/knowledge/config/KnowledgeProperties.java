package com.free.knowledge.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * free-knowledge 业务参数。
 * <p>
 * 本地 {@code application.yml} 与 {@code docs/nacos/free-knowledge.yml} 各有一份，
 * Nacos 会覆盖本地；改切块参数时两处都要同步。
 */
@Data
@Component
@ConfigurationProperties(prefix = "knowledge")
public class KnowledgeProperties {

    private Ingest ingest = new Ingest();
    private Chunk chunk = new Chunk();
    private Internal internal = new Internal();

    @Data
    public static class Ingest {
        /** 单篇 Markdown 的字符上限 */
        private int maxContentChars = 2_000_000;
    }

    @Data
    public static class Chunk {
        /** 目标块大小（字符） */
        private int targetSize = 500;
        /** 单块硬上限 */
        private int maxSize = 800;
        /** 低于该长度的文本块尽量与上一块合并 */
        private int minSize = 120;
        /** 相邻文本块重叠字符数 */
        private int overlap = 60;
        /** 表格等无法自然切分时的绝对上限 */
        private int maxChunkChars = 4_000;
    }

    @Data
    public static class Internal {
        /** /internal/** 调用凭证；为空时内部接口拒绝所有请求 */
        private String token = "";
    }
}
