package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "批量创建待建指标")
public class MetricSuggestionBatchCreateDTO {

    @NotEmpty(message = "ids 不能为空")
    @Schema(description = "候选 ID 列表，最多 50 个", requiredMode = Schema.RequiredMode.REQUIRED)
    private List<Long> ids;
}
