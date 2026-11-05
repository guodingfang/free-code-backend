package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "指标列表查询参数")
public class MetricListDTO {

    private Integer page;

    private Integer pageSize;

    @Schema(description = "编码或名称关键词")
    private String keyword;

    private Long moduleId;

    @Schema(description = "active / archived")
    private String status;

    @Schema(description = "remote / local / metric_service")
    private String calcMode;
}
