package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "授予文档权限")
public class DocumentAclGrantDTO {

    @NotNull(message = "documentId 不能为空")
    private Long documentId;

    @NotBlank(message = "subjectType 不能为空")
    @Schema(description = "user / role", allowableValues = {"user", "role"})
    private String subjectType;

    @NotNull(message = "subjectId 不能为空")
    private Long subjectId;

    @NotBlank(message = "permission 不能为空")
    @Schema(description = "view / edit")
    private String permission;
}
