package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.Map;

@Data
@Schema(description = "页面逻辑索引重建请求")
public class PageIndexRebuildDTO {

    @NotNull(message = "pageId 不能为空")
    @Schema(description = "free-page 页面 ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long pageId;

    @Schema(description = "读取环境：dev/test/pre/prod，缺省 prod；仅在未直接传 schema 时使用")
    private String env;

    @Schema(description = "可选：直接传 PageSchema（发布回调 / 前端推送），传了就不再调 free-page")
    private Map<String, Object> schema;

    @Schema(description = "可选：页面 schema 版本，缺省取 schema.version")
    /** 页面语义化版本号（1.0.x）；缺省从 schema.version 或 free-page 取 */
    private String version;

    @Schema(description = "可选：页面名称，缺省取 schema.pageName")
    private String pageName;

    @Schema(description = "可选：所属模块 ID，缺省取 schema.moduleId")
    private Long moduleId;

    @Schema(description = "schemaHash 未变化时是否强制重建，默认 false")
    private Boolean force;
}
