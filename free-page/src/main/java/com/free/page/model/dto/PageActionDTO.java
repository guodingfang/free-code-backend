package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

@Schema(description = "页面操作请求（发布/下线/恢复/删除）")
@Data
public class PageActionDTO {

    @Schema(description = "页面ID", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "id 不能为空")
    private Long id;

    @Schema(description = "是否强制删除（物理删除，谨慎使用）")
    private Boolean force;

    @Schema(description = "目标环境：test / pre / prod。发布缺省为 prod；下线缺省表示全部环境")
    @Pattern(regexp = "test|pre|prod", message = "env 只能是 test / pre / prod")
    private String env;
}
