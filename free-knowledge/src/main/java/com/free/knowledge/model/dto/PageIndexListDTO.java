package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "页面逻辑索引列表查询")
public class PageIndexListDTO {

    @Schema(description = "页面名称 / 摘要关键词")
    private String keyword;

    private Long moduleId;

    @Schema(description = "页码，从 1 开始")
    private Integer page;

    @Schema(description = "每页数量，最大 100")
    private Integer pageSize;
}
