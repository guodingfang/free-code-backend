package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "更新指标")
public class MetricUpdateDTO extends MetricCreateDTO {

    @NotNull(message = "id 不能为空")
    @Schema(description = "指标 ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long id;
}
