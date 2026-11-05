package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Schema(description = "文档版本")
public class DocumentVersionVO {

    private Long id;

    private Long documentId;

    private Integer version;

    private String contentHash;

    private Integer charCount;

    private Integer headingCount;

    private Integer chunkCount;

    private String parserVersion;

    private String chunkerVersion;

    private String ingestStatus;

    private String errorMessage;

    private Long operatorId;

    private String operator;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
