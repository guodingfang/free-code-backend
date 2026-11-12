package com.free.knowledge.model.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("rq_document_acl")
public class RqDocumentAcl extends BaseEntity {

    private Long documentId;
    /** user / role */
    private String subjectType;
    private Long subjectId;
    /** view / edit */
    private String permission;
    private String createdBy;
}
