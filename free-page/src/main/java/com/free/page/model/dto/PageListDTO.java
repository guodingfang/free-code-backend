package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "页面列表查询参数")
public class PageListDTO {

    @Schema(description = "页码", example = "1")
    private Integer page;

    @Schema(description = "每页条数", example = "10")
    private Integer pageSize;

    @Schema(description = "关键词搜索")
    private String keyword;

    @Schema(description = "页面状态筛选：draft/published/offline")
    private String status;

    @Schema(description = "模块ID筛选")
    private Long moduleId;

    @Schema(description = "访问路径筛选（规范化后模糊匹配，大小写不敏感）")
    private String path;

    @Schema(description = "是否查询已删除的页面")
    private Boolean deleted;
}
