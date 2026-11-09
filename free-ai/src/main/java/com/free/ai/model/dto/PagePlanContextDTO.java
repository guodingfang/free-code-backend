package com.free.ai.model.dto;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * Plan 上下文。字段都视为数据，不参与系统指令。
 */
@Data
@Schema(description = "页面规划上下文")
public class PagePlanContextDTO {

    @Schema(description = "页面 ID，仅用于上下文与知识检索过滤")
    private String pageId;

    @Schema(description = "模块 ID，仅用于上下文与知识检索过滤")
    private String moduleId;

    @Schema(description = "当前 PageSchema（可为空，用于修改场景）")
    private JsonNode pageSchema;

    @Schema(description = "知识检索过滤条件，原样传给 free-knowledge")
    private JsonNode knowledgeFilters;

    @Schema(description = "可用组件目录；不传则由 free-knowledge 补齐")
    private JsonNode componentCatalog;

    @Schema(description = "语言，缺省 zh-CN")
    private String locale;
}
