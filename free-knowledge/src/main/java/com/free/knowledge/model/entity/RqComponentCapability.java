package com.free.knowledge.model.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 组件能力物化（rq_component_capability），供 AI 规划 / 生成读取。
 * <p>
 * 事实源仍是 free-page 的 pg_component + Mongo component_schemas；本表是同步出来的可检索副本。
 * sync 时从描述符派生 {@link ComponentContract}；{@code schema_source=registry/manual} 的契约
 * 不会被 sync 覆盖。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "rq_component_capability", autoResultMap = true)
public class RqComponentCapability extends BaseEntity {

    /** 组件 code，对应 PageSchema element.type */
    private String type;

    private String name;

    private String groupName;

    /** system / composite / business */
    private String source;

    private String semanticDesc;

    private String useWhen;

    /**
     * 机器可读契约的整体值。由 free-page 的组件描述符派生，四部分（props/events/slots/binding）
     * 一起生成、一起替换，所以只占一列；对外仍按 propsSchema 等具名字段返回。
     */
    @TableField(typeHandler = JacksonTypeHandler.class)
    private ComponentContract contract;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> childTypes;

    private String schemaVersion;

    /** registry / derived / manual */
    private String schemaSource;

    private BigDecimal confidence;

    private LocalDateTime syncedAt;

    @TableLogic
    private Integer deleted;
}
