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
    /** 语义化版本号（1.0.x）；历史整数迁移为 1.0.N */
    private String version;
    private String operator;
    /** 操作人用户 ID（逻辑引用 free_system.sys_user.id） */
    private Long operatorId;
    private String remark;
    private String schemaRef;
}
