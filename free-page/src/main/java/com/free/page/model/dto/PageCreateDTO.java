package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Schema(description = "新建页面请求")
@Data
public class PageCreateDTO {

    @Schema(description = "页面名称", example = "首页")
    @NotBlank(message = "页面名不能为空")
    private String name;

    @Schema(description = "页面描述")
    private String description;

    @Schema(description = "作者", example = "admin")
    private String author;
}
