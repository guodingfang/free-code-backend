package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
@Schema(description = "知识关键词检索参数")
public class KnowledgeSearchDTO {

    @NotBlank(message = "query 不能为空")
    @Schema(description = "检索词", requiredMode = Schema.RequiredMode.REQUIRED)
    private String query;

    @Valid
    @Schema(description = "过滤条件；不传表示不限制（仍默认排除 confidential、只搜 active）")
    private KnowledgeSearchFilterDTO filters;

    @Schema(description = "页码，从 1 开始；与 pageSize 一起使用", example = "1")
    private Integer page;

    @Schema(description = "每页条数，1–50；缺省 12。传 pageSize 时忽略 topK", example = "20")
    private Integer pageSize;

    @Schema(description = "兼容旧参数：不传 pageSize 时作为第一页的条数，1–50，缺省 12")
    private Integer topK;

    @Schema(description = "检索模式：keyword（缺省，MySQL ngram 关键词）或 hybrid"
            + "（关键词 + 向量 RRF 融合；向量不可用时自动退回 keyword）")
    private String mode;
}
