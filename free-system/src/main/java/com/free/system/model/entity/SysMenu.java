package com.free.system.model.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 菜单/权限点实体
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("sys_menu")
public class SysMenu extends BaseEntity {

    private Long parentId;
    private String code;
    private String label;
    private String icon;
    private String path;
    private Integer sort;
    private Integer visible;

    /** catalog 目录 / menu 菜单 / button 按钮，见 {@link com.free.system.model.enums.MenuType} */
    private String type;
}
