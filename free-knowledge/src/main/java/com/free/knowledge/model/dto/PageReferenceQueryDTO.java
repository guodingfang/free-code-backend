package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "参考页面查询（内部）")
public class PageReferenceQueryDTO {

    @Schema(description = "模块 ID")
    private Long moduleId;

    @Schema(description = "需求关键词，用于匹配页面名 / 摘要")
    private String query;

    @Schema(description = "返回页面数，默认 3，最大 5")
    private Integer limit;
}
