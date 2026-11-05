package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "重建文档索引参数")
public class DocumentReindexDTO {

    @NotNull(message = "id 不能为空")
    @Schema(description = "文档 ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long id;

    @Schema(description = "要重建的版本号；缺省为当前版本")
    private Integer version;
}
