package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Schema(description = "知识任务记录")
public class JobVO {

    private Long id;

    @Schema(description = "ingest / reindex / page_index / embed / plan / generate / repair")
    private String jobType;

    private Long bizId;

    @Schema(description = "queued / running / waiting_confirm / succeeded / failed")
    private String status;

    @Schema(description = "执行阶段，如 chunked / indexed")
    private String stage;

    private Long userId;

    private String username;

    private Long moduleId;

    private Long pageId;

    private String inputRef;

    private String outputRef;

    private String errorCode;

    private String errorMessage;

    private Integer attempts;

    private Integer tokenIn;

    private Integer tokenOut;

    private Long latencyMs;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    private LocalDateTime createdAt;
}
