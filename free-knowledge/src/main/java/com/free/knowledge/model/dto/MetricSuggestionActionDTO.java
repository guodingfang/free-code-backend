package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "待建指标候选操作")
public class MetricSuggestionActionDTO {

    @NotNull(message = "id 不能为空")
    private Long id;
}
