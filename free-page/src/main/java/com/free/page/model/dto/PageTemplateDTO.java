package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "页面存为模板请求")
public class PageTemplateDTO {

    @Schema(description = "页面ID", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "id 不能为空")
    private Long id;

    @Schema(description = "模板名称", requiredMode = Schema.RequiredMode.REQUIRED, example = "首页模板")
    @NotBlank(message = "模板名不能为空")
    private String name;

    @Schema(description = "模板描述")
    private String description;

    @Schema(description = "作者")
    private String author;
}
