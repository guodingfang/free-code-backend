package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 生成范例池列表查询（分页）。
 */
@Data
@Schema(description = "生成范例池列表查询")
public class ExemplarListDTO {

    @Schema(description = "需求原文 / 摘要关键词（子串、忽略大小写）")
    private String keyword;

    @Schema(description = "模块 ID")
    private Long moduleId;

    @Schema(description = "来源：user / eval / unknown；不传 = 全部")
    private String source;

    @Schema(description = "是否启用；不传 = 全部（启用 + 停用）")
    private Boolean enabled;

    @Schema(description = "页码，从 1 开始", example = "1")
    private Integer page;

    @Schema(description = "每页数量，最大 100", example = "20")
    private Integer pageSize;
}
