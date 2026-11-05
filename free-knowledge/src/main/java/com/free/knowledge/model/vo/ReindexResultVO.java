package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "重建索引结果")
public class ReindexResultVO {

    private Long documentId;

    private Integer version;

    private Integer charCount;

    private Integer headingCount;

    private Integer chunkCount;

    private String ingestStatus;
}
