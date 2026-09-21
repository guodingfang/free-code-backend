package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.Map;

@Data
@Schema(description = "创建模板请求")
public class TemplateCreateDTO {

    @Schema(description = "模板名称", requiredMode = Schema.RequiredMode.REQUIRED, example = "首页模板")
    @NotBlank(message = "模板名不能为空")
    private String name;

    @Schema(description = "模板描述")
    private String description;

    @Schema(description = "预览图URL")
    private String previewImg;

    @Schema(description = "作者")
    private String author;

    @Schema(description = "页面Schema结构")
    private Map<String, Object> schema;
}
