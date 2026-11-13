package com.free.knowledge.model.dto;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "提交后台任务")
public class TaskEnqueueDTO {

    @Schema(description = "document_reindex / embedding_rebuild / page_index_rebuild")
    private String taskType;

    private Long bizId;

    private Long moduleId;

    @Schema(description = "任务参数，按 taskType 解释")
    private JsonNode payload;

    private Integer priority;

    private Integer maxAttempts;

    @Schema(description = "幂等键；为空时按 taskType + bizId + payload 生成")
    private String idempotencyKey;
}
