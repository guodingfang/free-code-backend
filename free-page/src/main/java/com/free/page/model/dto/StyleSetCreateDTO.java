package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.Map;

@Data
@Schema(description = "创建样式集参数")
public class StyleSetCreateDTO {

    @NotBlank(message = "样式集编码不能为空")
    @Schema(description = "样式集编码", example = "primaryTheme")
    private String code;

    @NotBlank(message = "样式集名称不能为空")
    @Schema(description = "样式集名称", example = "主题色")
    private String name;

    @Schema(description = "样式集描述")
    private String description;

    @Schema(description = "状态 0-禁用 1-启用", example = "1")
    private Integer status;

    @Schema(description = "设计Token")
    private Map<String, Object> tokens;
}
