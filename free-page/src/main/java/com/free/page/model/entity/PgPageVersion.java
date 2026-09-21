package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 页面版本快照实体
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("pg_page_version")
public class PgPageVersion extends BaseEntity {

    private Long pageId;
    private Integer version;
    private String operator;
    private String remark;
    private String schemaRef;
}
