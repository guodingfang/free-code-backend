package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "文档权限查询")
public class DocumentAclListDTO {

    @NotNull(message = "documentId 不能为空")
    private Long documentId;
}
