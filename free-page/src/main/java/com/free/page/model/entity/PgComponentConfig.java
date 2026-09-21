package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "pg_component_config", autoResultMap = true)
public class PgComponentConfig extends BaseEntity {

    private String type;
    private String source;
    private String name;
    private String groupName;
    private Integer sort;
    private Integer disabled;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> childTypes;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private Object defaultConfig;

    @TableLogic
    private Integer deleted;
}
