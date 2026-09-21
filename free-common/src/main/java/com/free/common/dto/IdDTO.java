package com.free.common.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 通用 ID 请求（各服务共用）
 */
@Data
@Schema(description = "通用ID请求")
public class IdDTO {

    @Schema(description = "资源ID", requiredMode = Schema.RequiredMode.REQUIRED, example = "1")
    @NotNull(message = "id 不能为空")
    private Long id;
}
