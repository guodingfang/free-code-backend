package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "组件列表查询参数")
public class ComponentListDTO extends GenericListDTO {

    @Schema(description = "组件类别筛选：system/composite/business", example = "composite")
    private String type;

    @Schema(description = "组件面板分组筛选，精确匹配（如 Charts / FormItems）", example = "Charts")
    private String groupName;

    @Schema(description = "状态筛选：draft/published/offline/deprecated，也兼容 0/1/2/3",
            example = "published")
    private String status;

    @Schema(description = "是否返回 content 子树：1=返回，0/不传=不返回", example = "1")
    private Integer includeContent;

    @Schema(description = "是否返回 schema 描述符（system/business 的 attrs/config/events/slots）："
            + "1=返回，0/不传=不返回。供知识域同步组件契约使用，编辑器面板不需要",
            example = "0")
    private Integer includeSchema;
}
