package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "关联统一查询参数")
public class LinkListDTO {

    @NotBlank(message = "sourceType 不能为空")
    @Schema(description = "源类型：document / page / metric / dataSource", requiredMode = Schema.RequiredMode.REQUIRED)
    private String sourceType;

    @NotNull(message = "sourceId 不能为空")
    @Schema(description = "源 ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long sourceId;

    @Schema(description = "目标类型；不传表示该源关联的全部类型")
    private String targetType;

    @Schema(description = "关联类型；不传表示全部")
    private String linkType;
}
