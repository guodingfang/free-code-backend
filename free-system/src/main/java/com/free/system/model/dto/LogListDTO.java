package com.free.system.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "日志列表查询参数")
public class LogListDTO {

    @Schema(description = "页码", example = "1")
    private Integer page;

    @Schema(description = "每页条数", example = "10")
    private Integer pageSize;

    @Schema(description = "关键词")
    private String keyword;

    @Schema(description = "操作类型筛选")
    private String action;
}
