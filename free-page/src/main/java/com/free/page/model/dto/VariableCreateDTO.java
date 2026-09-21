package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "创建变量参数")
public class VariableCreateDTO {

    @NotBlank(message = "变量编码不能为空")
    @Schema(description = "变量编码", example = "apiBaseUrl")
    private String code;

    @NotBlank(message = "变量名称不能为空")
    @Schema(description = "变量名称", example = "API基础地址")
    private String name;

    @NotNull(message = "模块ID不能为空")
    @Schema(description = "所属模块ID")
    private Long moduleId;

    @Schema(description = "值类型", example = "string")
    private String valueType;

    @Schema(description = "变量值")
    private Object value;

    @Schema(description = "变量描述")
    private String description;

    @Schema(description = "状态 0-禁用 1-启用", example = "1")
    private Integer status;
}
