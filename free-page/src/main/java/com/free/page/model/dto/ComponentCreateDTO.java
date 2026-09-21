package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.Map;

@Schema(description = "新建组件请求")
@Data
public class ComponentCreateDTO {

    @Schema(description = "组件编码", example = "my-button")
    @NotBlank(message = "组件编码不能为空")
    private String code;

    @Schema(description = "组件名称", example = "自定义按钮")
    @NotBlank(message = "组件名称不能为空")
    private String name;

    @Schema(description = "所属模块ID")
    private Long moduleId;

    @Schema(description = "组件描述")
    private String description;

    @Schema(description = "状态：1启用 0停用", example = "1")
    private Integer status;

    @Schema(description = "可见性：public/private", example = "public")
    private String visibility;

    @Schema(description = "版本号", example = "1.0.0")
    private String version;

    @Schema(description = "作者")
    private String author;

    @Schema(description = "组件内容（大 JSON，存 MongoDB）")
    private Map<String, Object> content;
}
