package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "物料空间列表查询参数")
public class MaterialSpaceListDTO {

    @Schema(description = "关键词，匹配空间名称或编码")
    private String keyword;
}
