package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("pg_component")
public class PgComponent extends BaseEntity {

    private String code;
    private String name;
    private Long moduleId;
    private String description;
    private Integer status;
    private String visibility;
    private String version;
    private String author;
    private String contentRef;
    @TableLogic
    private Integer deleted;
}
