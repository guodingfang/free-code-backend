package com.free.system.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Schema(description = "新建菜单请求")
@Data
public class MenuCreateDTO {

    @Schema(description = "父菜单ID，0表示根菜单", example = "0")
    private Long parentId;

    @Schema(description = "权限码", example = "pages")
    @NotBlank(message = "权限码不能为空")
    private String code;

    @Schema(description = "菜单名称", example = "页面管理")
    @NotBlank(message = "菜单名不能为空")
    private String label;

    @Schema(description = "图标", example = "File")
    private String icon;

    @Schema(description = "路由路径", example = "/pages")
    private String path;

    @Schema(description = "排序", example = "1")
    private Integer sort;

    @Schema(description = "是否可见：1是 0否", example = "1")
    private Integer visible;

    @Schema(description = "类型：catalog 目录 / menu 菜单 / button 按钮；缺省 menu，兼容旧值 1=menu、2=button",
            allowableValues = {"catalog", "menu", "button"}, example = "menu")
    private String type;
}
