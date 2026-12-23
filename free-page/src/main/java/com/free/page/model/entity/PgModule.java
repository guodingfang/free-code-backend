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

    /**
     * 已启用的可选扩展能力 id 列表（如 {@code date-switch}）。
     * <p>
     * 自由 JSON 数组：不校验 id 是否已安装，未知能力原样保存、由前端忽略；存量模块缺省视为 {@code []}。
     */
    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> extensions;

    /**
     * 模块级扩展能力默认配置：按能力 id 索引的自由 JSON 对象（如
     * {@code {"date-switch":{"segments":[...]}}}）。
     * <p>
     * 后端只原样存取，不校验 / 不解析内部结构；未知能力 id 同样照存。
     * 存量模块缺省视为 {@code {}}。
     */
    @TableField(typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> extensionConfigs;

    @TableLogic
    private Integer deleted;
}
