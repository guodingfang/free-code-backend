package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 内部检索参数（供 free-ai 取知识引用）。
 * <p>
 * 过滤条件复用对外的 {@link KnowledgeSearchFilterDTO}；只返回 active 文档、
 * 默认排除 confidential，语义与 {@code /api/knowledge/search} 一致。
 */
@Data
@Schema(description = "内部知识检索参数")
public class KnowledgeRetrieveDTO {

    @NotBlank(message = "query 不能为空")
    @Schema(description = "检索问题", requiredMode = Schema.RequiredMode.REQUIRED)
    private String query;

    @Schema(description = "返回条数，默认 8，上限 20", example = "8")
    private Integer topK;

    @Schema(description = "hybrid（缺省）或 keyword；向量不可用时自动退回 keyword")
    private String mode;

    @Schema(description = "单块正文最大字符数，默认 1200，上限 4000", example = "1200")
    private Integer maxCharsPerChunk;

    @Valid
    @Schema(description = "过滤条件，语义同 /api/knowledge/search")
    private KnowledgeSearchFilterDTO filters;
}
