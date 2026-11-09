package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "重新抽取待建指标候选")
public class MetricSuggestionRebuildDTO {

    @NotNull(message = "documentId 不能为空")
    private Long documentId;

    @Schema(description = "文档版本；缺省为当前版本")
    private Integer version;
}
