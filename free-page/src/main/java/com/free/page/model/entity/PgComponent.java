package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;
import java.util.Map;

/**
 * 组件注册表 + 组件资产合并后的统一组件表。
 * <p>
 * 所有组件都在这里，用 {@link #type} 区分类别：
 * system（系统基础）、composite（组合自定义）、business（业务组件）。
 * {@link #code} 是 PageSchema 里 element.type 的取值。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "pg_component", autoResultMap = true)
public class PgComponent extends BaseEntity {

    /** 组件类型编码，对应 PageSchema element.type */
    private String code;

    /** 组件类别：system / composite / business */
    private String type;

    private String name;

    /** 编辑器组件面板分组 */
    private String groupName;

    /** 组件图标：图标名或 URL，供编辑器组件面板展示 */
    private String icon;

    private String description;

    /**
     * 0=停止（草稿/停用）、1=启用（已发布）、2=下线、3=废弃。
     * 前端可用字符串状态筛选，由 ComponentServiceImpl 做映射。
     */
    private Integer status;

    /** 面板排序 */
    private Integer sort;

    private String version;
    private String author;
    /** 创建者用户 ID（逻辑引用 free_system.sys_user.id） */
    private Long authorId;
    /** 允许包含的子组件类型 */
    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> childTypes;

    /** system / business：MongoDB component_schemas._id（整份前端组件描述符） */
    private String schemaRef;

    /** composite：MongoDB component_contents._id（由基础组件搭出的结构） */
    private String contentRef;

    /** 仅详情 / includeSchema 时填充；不是 MySQL 字段 */
    @TableField(exist = false)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Map<String, Object> schema;

    /** 仅 includeContent=1 或详情接口填充；不是 MySQL 字段 */
    @TableField(exist = false)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Map<String, Object> content;

    @TableLogic
    private Integer deleted;
}
