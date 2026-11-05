package com.free.knowledge.model.entity;

import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;

/**
 * 需求文档 ↔ 页面（rq_doc_page_link）。
 * <p>
 * (document_id, page_id, relation_type) 唯一；doc_version / page_version 为空表示始终指向当前版本。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("rq_doc_page_link")
public class RqDocPageLink extends BaseEntity {

    private Long documentId;

    private Integer docVersion;

    private Long pageId;

    private Integer pageVersion;

    /** implements / mentions / affects */
    private String relationType;

    private BigDecimal confidence;

    /** manual / auto */
    private String source;

    @TableLogic
    private Integer deleted;
}
