package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "页面回滚请求")
public class PageRollbackDTO {

    @Schema(description = "页面ID", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "id 不能为空")
    private Long id;

    @Schema(description = "回滚到的版本号", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "version 不能为空")
    /** 语义化版本号（1.0.x）；兼容旧前端回传的整数（按 1.0.N 归一） */
    private String version;
}
