package com.free.ai.model.dto;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 按 Plan 生成页面（SSE）。
 * <p>
 * planId 用于归属校验；plan 可传用户确认/编辑后的版本，未传时取草稿中的版本。
 */
@Data
@Schema(description = "按规划生成页面")
public class PageGenerateDTO {

    @Schema(description = "Plan ID；与 plan 至少传一个")
    private String planId;

    private String conversationId;

    @Schema(description = "完整 Plan JSON；不传则读取 planId 对应的草稿")
    private JsonNode plan;

    @Schema(description = "页面 ID，仅用于上下文，不写库")
    private String pageId;

    @Schema(description = "模块 ID（可选；不传时沿用规划草稿里的 moduleId）")
    private String moduleId;

    @Schema(description = "当前 PageSchema（修改场景可选）")
    private JsonNode pageSchema;

    @Schema(description = "组件目录；不传则由 free-knowledge 补齐")
    private JsonNode componentCatalog;

    @Size(max = 60000, message = "message 不能超过 60000 字符")
    private String message;

    private String locale;

    @Schema(description = "参考图 id 列表：先调 /api/ai/images/upload 获取。"
            + "图片只用于理解需求，不会写进生成的 PageSchema")
    @Size(max = 4, message = "最多 4 张参考图")
    private List<String> imageIds;
}
