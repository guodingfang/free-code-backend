package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.Map;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "pg_data_source", autoResultMap = true)
public class PgDataSource extends BaseEntity {

    private String code;
    private String name;
    private Integer status;
    private String sourceType;
    private String url;
    private String method;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> headers;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> params;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> body;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> result;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private Object mockData;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private Object interceptors;

    /** 数据契约：请求/响应样例与字段类型，供知识域 / AI 校验字段映射 */
    @TableField(typeHandler = JacksonTypeHandler.class)
    private Object contract;

    @TableLogic
    private Integer deleted;
}
