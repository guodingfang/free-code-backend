package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "页面权限查询")
public class PageAclListDTO {

    @NotNull(message = "pageId 不能为空")
    @Schema(description = "页面 ID")
    private Long pageId;
}
