package com.free.system.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "用户列表查询参数")
public class UserListDTO {

    @Schema(description = "页码", example = "1")
    private Integer page;

    @Schema(description = "每页条数", example = "10")
    private Integer pageSize;

    @Schema(description = "关键词（用户名/昵称）")
    private String keyword;

    @Schema(description = "状态：1启用 0停用")
    private Integer status;

    @Schema(description = "角色ID筛选")
    private Long roleId;
}
