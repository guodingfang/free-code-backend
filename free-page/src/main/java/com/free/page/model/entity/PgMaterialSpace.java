package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 物料空间（一级容器）：项目 / 团队 / 公共素材。
 * <p>
 * 每个物料属于且只属于一个空间；默认空间（code=default）由启动时自动创建，
 * 历史物料会被回填到默认空间，且默认空间不可删除。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("pg_material_space")
public class PgMaterialSpace extends BaseEntity {

    private String code;

    private String name;

    private String description;

    private Long ownerId;

    private String ownerName;

    /** 1=默认空间 / 0=普通空间 */
    private Integer isDefault;

    private Integer sort;

    /** 绑定的模块 ID（NULL=共享；默认空间恒为 NULL） */
    private Long moduleId;

    @TableLogic
    private Integer deleted;
}
