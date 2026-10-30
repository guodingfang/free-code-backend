package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 通用列表查询 DTO（模板/模块/数据源/变量/组件/字典/样式集）
 */
@Data
@Schema(description = "通用列表查询参数")
public class GenericListDTO {

    @Schema(description = "页码", example = "1")
    private Integer page;

    @Schema(description = "每页条数", example = "10")
    private Integer pageSize;

    @Schema(description = "关键词搜索")
    private String keyword;

    @Schema(description = "模块ID筛选（单模块，兼容旧参数）")
    private Long moduleId;

    @Schema(description = "模块ID列表筛选（多模块，取并集；与 moduleId 同时传时取交集）")
    private List<Long> moduleIds;
}
