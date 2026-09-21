package com.free.system.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "菜单列表查询参数")
public class MenuListDTO {

    @Schema(description = "角色ID（按角色筛选菜单）")
    private Long roleId;
}
