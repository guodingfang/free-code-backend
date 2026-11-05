package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "知识检索过滤条件")
public class KnowledgeSearchFilterDTO {

    @Schema(description = "归属模块 ID")
    private Long moduleId;

    @Schema(description = "关联页面 ID（依赖 rq_chunk.page_ids）")
    private Long pageId;

    @Schema(description = "指标编码，多个取并集")
    private List<String> metricCodes;

    @Schema(description = "密级；不传默认排除 confidential")
    private List<String> sensitivity;

    @Schema(description = "文档状态；不传默认 active")
    private List<String> status;

    @Schema(description = "文档类型：requirement / design / metric / other")
    private String docType;

    @Schema(description = "标签，多个取并集（切块 tags）")
    private List<String> tags;

    @Schema(description = "文档负责人")
    private Long ownerId;

    @Schema(description = "切块类型：requirement / metric_def / acceptance / table / narrative")
    private List<String> chunkTypes;
}
