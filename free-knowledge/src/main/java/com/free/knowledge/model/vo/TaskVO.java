package com.free.knowledge.model.vo;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Schema(description = "后台任务")
public class TaskVO {

    private Long id;
    private String taskType;
    private Long bizId;
    private Long moduleId;
    private JsonNode payload;
    private String status;
    private Integer priority;
    private Integer attempts;
    private Integer maxAttempts;
    private Integer progress;
    private String stage;
    private Boolean cancelRequested;
    private LocalDateTime nextRunAt;
    private String lastError;
    private Long createdBy;
    private String operator;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime finishedAt;

    /**
     * 仅 enqueue 返回：true 表示命中了幂等键，本次没有新建任务，
     * 返回的是已存在那条（status 是它当前状态，可能已是 succeeded）。
     */
    private Boolean deduplicated;
}
