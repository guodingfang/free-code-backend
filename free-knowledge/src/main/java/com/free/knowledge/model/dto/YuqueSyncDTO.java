package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "语雀子树同步参数")
public class YuqueSyncDTO {

    @Schema(description = "知识库命名空间，缺省取 knowledge.yuque.namespace")
    private String namespace;

    @Schema(description = "只同步该 TITLE 节点的子树；缺省取 knowledge.yuque.toc-root-uuid，为空表示整库")
    private String tocRootUuid;

    @Schema(description = "最多处理文档数，默认 50；上限由 knowledge.yuque.max-docs-per-sync 控制")
    private Integer limit;

    @Schema(description = "起始偏移（0 起），默认 0；配合响应 nextStart 分页续扫")
    private Integer start;

    private Long moduleId;

    @Schema(description = "requirement / design / metric / other；缺省按标题推断")
    private String docType;

    private List<String> tags;

    @Schema(description = "public / internal / confidential；缺省取 knowledge.yuque.default-sensitivity")
    private String sensitivity;

    @Schema(description = "单篇失败是否中断整批，缺省取 knowledge.yuque.fail-fast")
    private Boolean failFast;

    @Schema(description = "完整同步时把本次未出现的文档置为 archived，默认 false")
    private Boolean archiveMissing;
}
