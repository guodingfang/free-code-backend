package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "撤销文档权限")
public class DocumentAclRevokeDTO {

    @NotNull(message = "id 不能为空")
    private Long id;
}
