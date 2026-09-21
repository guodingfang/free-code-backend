package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.Map;

@Schema(description = "保存页面请求")
@Data
public class PageUpdateDTO {

    @Schema(description = "页面ID", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "id 不能为空")
    private Long id;

    @Schema(description = "页面 Schema 结构")
    private Map<String, Object> schema;

    @Schema(description = "操作人")
    private String operator;
}
