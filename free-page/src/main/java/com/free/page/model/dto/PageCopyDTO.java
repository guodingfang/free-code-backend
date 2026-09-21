package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "页面复制请求")
public class PageCopyDTO {

    @Schema(description = "源页面ID", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "id 不能为空")
    private Long id;

    @Schema(description = "新页面名称")
    private String name;

    @Schema(description = "作者")
    private String author;
}
