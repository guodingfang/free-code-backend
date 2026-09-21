package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "pg_variable", autoResultMap = true)
public class PgVariable extends BaseEntity {

    private String code;
    private String name;
    private Long moduleId;
    private String valueType;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private Object value;

    private String description;
    private Integer status;

    @TableLogic
    private Integer deleted;
}
