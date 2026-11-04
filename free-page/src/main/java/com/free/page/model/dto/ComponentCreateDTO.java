package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.List;
import java.util.Map;

@Schema(description = "新建组件请求")
@Data
public class ComponentCreateDTO {

    @Schema(description = "组件类型编码（PageSchema element.type）", example = "my-button")
    @NotBlank(message = "组件编码不能为空")
    private String code;

    @Schema(description = "组件名称", example = "自定义按钮")
    @NotBlank(message = "组件名称不能为空")
    private String name;

    @Schema(description = "组件类别：system/composite/business，缺省 composite",
            example = "composite")
    private String type;

    @Schema(description = "编辑器组件面板分组", example = "FormItems")
    private String groupName;

    @Schema(description = "组件图标：图标名或 URL", example = "icon-button")
    private String icon;

    @Schema(description = "组件描述")
    private String description;

    @Schema(description = "状态：1启用 0停用", example = "1")
    private Integer status;

    @Schema(description = "面板排序", example = "10")
    private Integer sort;

    @Schema(description = "版本号", example = "1.0.0")
    private String version;

    @Schema(description = "允许包含的子组件类型")
    private List<String> childTypes;

    @Schema(description = "system/business 组件描述符（整份前端 *Schema.ts：attrs/config/events/slots），存 MongoDB")
    private Map<String, Object> schema;

    @Schema(description = "composite 组件的组合结构（由基础组件搭出的样式/结构），存 MongoDB")
    private Map<String, Object> content;
}
