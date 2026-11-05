package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "文档切块分页查询参数")
public class DocumentChunkListDTO {

    @NotNull(message = "documentId 不能为空")
    @Schema(description = "文档 ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long documentId;

    @Schema(description = "版本号；缺省为当前版本")
    private Integer version;

    @Schema(description = "页码，从 1 开始", example = "1")
    private Integer page;

    @Schema(description = "每页条数，1–200，缺省 20", example = "20")
    private Integer pageSize;
}
