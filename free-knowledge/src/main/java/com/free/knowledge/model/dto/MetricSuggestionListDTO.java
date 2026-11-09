package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "待建指标候选列表")
public class MetricSuggestionListDTO {

    @Schema(description = "按文档过滤")
    private Long documentId;

    @Schema(description = "pending（缺省）/ created / ignored")
    private String status;

    @Schema(description = "名称关键词")
    private String keyword;

    private Integer page;

    private Integer pageSize;
}
