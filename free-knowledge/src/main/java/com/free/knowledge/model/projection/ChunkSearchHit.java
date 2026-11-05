package com.free.knowledge.model.projection;

import lombok.Data;

/**
 * FULLTEXT 检索的轻量投影：只取排序所需字段，正文 / JSON 列随后按 id 批量回表，
 * 避免在自定义 SQL 里手工处理 JacksonTypeHandler。
 */
@Data
public class ChunkSearchHit {

    private Long chunkId;

    private Long documentId;

    private Double score;
}
