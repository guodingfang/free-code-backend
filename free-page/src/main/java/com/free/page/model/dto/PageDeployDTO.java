package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

@Data
@Schema(description = "页面版本部署请求（把指定版本绑定到某个环境）")
public class PageDeployDTO {

    @Schema(description = "页面ID", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "id 不能为空")
    private Long id;

    @Schema(description = "版本号", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "version 不能为空")
    /** 语义化版本号（1.0.x）；兼容旧前端回传的整数（按 1.0.N 归一） */
    private String version;

    @Schema(description = "目标环境：test / pre / prod", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = "env 不能为空")
    @Pattern(regexp = "test|pre|prod", message = "env 只能是 test / pre / prod")
    private String env;
}
