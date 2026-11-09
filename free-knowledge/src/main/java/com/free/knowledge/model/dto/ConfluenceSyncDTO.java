package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "Confluence 空间同步参数")
public class ConfluenceSyncDTO {

    @Schema(description = "空间 key，例如 ENG")
    private String spaceKey;

    @Schema(description = "可选，仅同步带该 label 的页面")
    private String label;

    @Schema(description = "最多处理页数，默认 50；上限由 knowledge.confluence.max-pages-per-sync 控制")
    private Integer limit;

    @Schema(description = "起始偏移（0 起），默认 0；配合响应 nextStart 分页续扫")
    private Integer start;

    private Long moduleId;

    private String docType;

    private List<String> tags;

    private String sensitivity;

    @Schema(description = "单页失败是否中断整批，缺省取 knowledge.confluence.fail-fast")
    private Boolean failFast;

    @Schema(description = "完整同步时把本次未出现的页面置为 archived，默认 false")
    private Boolean archiveMissing;
}
