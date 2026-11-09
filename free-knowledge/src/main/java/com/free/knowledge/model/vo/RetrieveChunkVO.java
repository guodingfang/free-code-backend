package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
@Schema(description = "内部检索命中切块（正文已按 maxCharsPerChunk 截断）")
public class RetrieveChunkVO {

    private Long chunkId;

    private Long documentId;

    private String documentTitle;

    private Integer version;

    private String headingPath;

    private String chunkType;

    /** 供 LLM 使用的正文，已截断 */
    private String text;

    /** 与对外检索一致的摘要 */
    private String snippet;

    /** hybrid 时为 RRF 融合分，keyword 时为 FULLTEXT 分 */
    private Double score;

    private String sensitivity;
}
