package com.free.system.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "角色列表查询参数")
public class RoleListDTO {

    @Schema(description = "关键词（角色名/编码）")
    private String keyword;
}
