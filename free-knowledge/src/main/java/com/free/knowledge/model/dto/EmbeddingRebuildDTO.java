package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "embedding 重建参数；所有过滤条件取交集")
public class EmbeddingRebuildDTO {

    @Schema(description = "只处理指定文档；不传表示按其余条件扫描所有文档的当前版本")
    private Long documentId;

    @Schema(description = "配合 documentId 使用，只处理指定版本；不传表示当前版本")
    private Integer version;

    @Schema(description = "只处理指定模块下的文档")
    private Long moduleId;

    @Schema(description = "为 true 时已 embedded 的切块也重嵌；缺省 false，仅处理"
            + "未嵌入、失败、或模型/维度与当前配置不一致的切块")
    private Boolean force;
}
