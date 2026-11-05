package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "删除关联参数")
public class LinkDeleteDTO {

    @NotNull(message = "id 不能为空")
    @Schema(description = "关联记录 ID（页面关联 / 指标关联 / 指标数据源绑定）",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private Long id;
}
