package com.free.system.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.List;

@Schema(description = "新建角色请求")
@Data
public class RoleCreateDTO {

    @Schema(description = "角色编码", example = "editor")
    @NotBlank(message = "角色编码不能为空")
    private String code;

    @Schema(description = "角色名称", example = "编辑者")
    @NotBlank(message = "角色名不能为空")
    private String name;

    @Schema(description = "角色描述")
    private String description;

    @Schema(description = "关联的菜单权限码列表")
    private List<String> menuCodes;
}
