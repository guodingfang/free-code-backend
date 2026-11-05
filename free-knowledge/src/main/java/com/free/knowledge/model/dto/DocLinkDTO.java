package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 文档 ↔ 页面 / 指标关联操作。统一用 action 区分 bind / unbind / list。
 */
@Data
@Schema(description = "文档关联操作")
public class DocLinkDTO {

    @Schema(description = "bind / unbind / list；缺省 bind", requiredMode = Schema.RequiredMode.REQUIRED)
    private String action;

    @Schema(description = "关联记录 ID，unbind 时可用")
    private Long id;

    @Schema(description = "文档 ID")
    private Long documentId;

    @Schema(description = "页面 ID")
    private Long pageId;

    @Schema(description = "指标 ID")
    private Long metricId;

    @Schema(description = "页面关联：implements / mentions / affects；指标关联：defines / uses / acceptance")
    private String relationType;

    @Schema(description = "relationType 的别名（前端契约用 linkType）；二者都传以 relationType 为准")
    private String linkType;

    @Schema(description = "关联时的文档版本；为空表示始终指向当前版本")
    private Integer docVersion;

    @Schema(description = "关联时的页面版本；为空表示页面本身")
    private Integer pageVersion;

    @Schema(description = "关联置信度 0–1")
    private BigDecimal confidence;

    @Schema(description = "来源：manual（缺省）/ auto")
    private String source;

    @Schema(description = "指标证据切块 ID，必须属于该文档")
    private Long evidenceChunkId;
}
