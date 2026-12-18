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
    /**
     * URL 段（kebab），如 {@code new-energy-shaanxi}；页面地址形如 {@code /<slug>/<path>}。
     * <p>
     * 由后端按 code 自动生成、允许手改；一旦对外发布就不该再改（改了等于废掉该模块所有页面链接）。
     */
    private String slug;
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
