package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("pg_page")
public class PgPage extends BaseEntity {

    private String name;
    private String description;
    private String status;
    private Integer version;
    private String author;
    private String previewImg;
    private Long moduleId;
    @TableLogic
    private Integer deleted;
}
