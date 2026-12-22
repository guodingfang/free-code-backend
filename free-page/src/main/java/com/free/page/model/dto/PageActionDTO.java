package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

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

    @Schema(description = "批量发布目标环境（可选；非空时优先于 env）：一次生成一个新版本并原子更新全部目标环境指针")
    private List<@Pattern(regexp = "test|pre|prod", message = "env 只能是 test / pre / prod") String> envs;

    @Schema(description = "发布版本号（可选；不传 = 补丁位 +1）。格式 主.次.补丁，同一页面不可重复",
            example = "1.0.15")
    @Pattern(regexp = "^\\d+\\.\\d+\\.\\d+$", message = "version 格式必须是 主.次.补丁（如 1.0.14）")
    private String version;

    @Schema(description = "版本备注（可选，≤200 字，与微信小程序发布备注对齐）")
    @Size(max = 200, message = "remark 不能超过 200 字符")
    private String remark;
}
