package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "从模板创建页面请求")
public class TemplateCreatePageDTO {

    @Schema(description = "模板ID", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "id 不能为空")
    private Long id;

    @Schema(description = "新页面名称", requiredMode = Schema.RequiredMode.REQUIRED, example = "我的页面")
    @NotBlank(message = "页面名不能为空")
    private String name;

    @Schema(description = "作者")
    private String author;
}
