package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "批量绑定文档与指标")
public class MetricBatchLinkDTO {

    @NotNull(message = "documentId 不能为空")
    @Schema(description = "文档 ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long documentId;

    @NotEmpty(message = "metricIds 不能为空")
    @Schema(description = "指标 ID 列表，最多 100 个", requiredMode = Schema.RequiredMode.REQUIRED)
    private List<Long> metricIds;

    @Schema(description = "关系类型：defines（缺省）/ uses / acceptance")
    private String relationType;

    @Schema(description = "证据切块 ID（可选，必须属于该文档）")
    private Long evidenceChunkId;
}
