package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("pg_page_acl")
public class PgPageAcl extends BaseEntity {

    private Long pageId;
    /** user / role */
    private String subjectType;
    private Long subjectId;
    /** view / edit / publish / delete */
    private String permission;
    private String createdBy;
}
