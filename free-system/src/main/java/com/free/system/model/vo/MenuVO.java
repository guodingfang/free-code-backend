package com.free.system.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 菜单视图对象（含子菜单树）
 */
@Data
@Builder
public class MenuVO {

    private String id;
    private String parentId;
    private String code;
    private String label;
    private String icon;
    private String path;
    private Integer sort;
    private Integer visible;

    /** catalog 目录 / menu 菜单 / button 按钮 */
    private String type;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private List<MenuVO> children;
}
