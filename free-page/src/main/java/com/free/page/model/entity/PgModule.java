package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;
import java.util.Map;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "pg_module", autoResultMap = true)
public class PgModule extends BaseEntity {

    private String code;
    private String name;
    private String description;
    private Integer status;
    private String leader;
    private String icon;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> envs;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<Long> styleSetIds;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> defaultDictScopes;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private Object interceptors;

    @TableLogic
    private Integer deleted;
}
