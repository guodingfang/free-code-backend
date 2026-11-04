package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("pg_template")
public class PgTemplate extends BaseEntity {

    private String name;
    private String description;
    private String previewImg;
    private String author;
    /** 创建者用户 ID（逻辑引用 free_system.sys_user.id） */
    private Long authorId;
    private String schemaRef;
    @TableLogic
    private Integer deleted;
}
