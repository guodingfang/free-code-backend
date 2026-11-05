package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "知识任务列表查询参数")
public class JobListDTO {

    private Integer page;

    private Integer pageSize;

    @Schema(description = "ingest / reindex / page_index / embed / plan / generate / repair")
    private String jobType;

    @Schema(description = "running / succeeded / failed 等")
    private String status;

    @Schema(description = "任务对应的业务对象 ID（文档 ID / 页面 ID 等）")
    private Long bizId;

    private Long moduleId;

    private Long pageId;

    @Schema(description = "操作人用户 ID；不传表示不限")
    private Long userId;
}
