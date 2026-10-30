package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.Map;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("pg_component")
public class PgComponent extends BaseEntity {

    private String code;
    private String name;
    private Long moduleId;
    private String description;

    /**
     * 0=draft（草稿/停用）、1=published（已发布/启用）、2=offline（已下线）、3=deprecated（已废弃）。
     * 前端可用字符串状态筛选，由 ComponentServiceImpl 做映射。
     */
    private Integer status;

    private String visibility;
    private String version;
    private String author;
    private String contentRef;

    /** 仅 includeContent=1 或详情接口填充；不是 MySQL 字段 */
    @TableField(exist = false)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Map<String, Object> content;

    @TableLogic
    private Integer deleted;
}
