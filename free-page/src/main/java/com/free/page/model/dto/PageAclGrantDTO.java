package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "授予页面权限")
public class PageAclGrantDTO {

    @NotNull(message = "pageId 不能为空")
    private Long pageId;

    @NotBlank(message = "subjectType 不能为空")
    @Schema(description = "user / role", allowableValues = {"user", "role"})
    private String subjectType;

    @NotNull(message = "subjectId 不能为空")
    private Long subjectId;

    @NotBlank(message = "permission 不能为空")
    @Schema(description = "view / edit / publish / delete")
    private String permission;
}
