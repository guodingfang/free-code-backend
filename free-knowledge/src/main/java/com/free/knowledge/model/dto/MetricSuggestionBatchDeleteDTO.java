package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "批量移除待建指标候选")
public class MetricSuggestionBatchDeleteDTO {

    @NotEmpty(message = "ids 不能为空")
    @Schema(description = "候选 ID 列表，最多 100 个", requiredMode = Schema.RequiredMode.REQUIRED)
    private List<Long> ids;
}
