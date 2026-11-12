package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "撤销页面权限")
public class PageAclRevokeDTO {

    @NotNull(message = "id 不能为空")
    @Schema(description = "权限记录 ID")
    private Long id;
}
