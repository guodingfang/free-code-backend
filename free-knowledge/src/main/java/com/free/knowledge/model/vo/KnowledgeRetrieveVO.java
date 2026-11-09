package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
@Schema(description = "内部知识检索结果")
public class KnowledgeRetrieveVO {

    /** keyword（含降级）或 hybrid */
    private String mode;

    private Boolean vectorUsed;

    /** 向量不可用或没有命中 */
    private Boolean fallback;

    private List<RetrieveChunkVO> chunks;

    private List<CitationVO> citations;
}
