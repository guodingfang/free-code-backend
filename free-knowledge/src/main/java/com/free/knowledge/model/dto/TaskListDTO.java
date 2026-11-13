package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "任务列表查询")
public class TaskListDTO {

    private Integer page;
    private Integer pageSize;
    private String taskType;
    private String status;
    private Long bizId;
}
