package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "物料空间列表查询参数")
public class MaterialSpaceListDTO {

    @Schema(description = "关键词，匹配空间名称或编码")
    private String keyword;

    @Schema(description = "模块 ID；传了就只返回关联到该模块的空间（不含默认空间）")
    private Long moduleId;
}
