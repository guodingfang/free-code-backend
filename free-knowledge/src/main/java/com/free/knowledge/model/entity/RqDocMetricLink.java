package com.free.knowledge.model.entity;

import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 需求文档 ↔ 指标（rq_doc_metric_link）。
 * <p>
 * evidence_chunk_id 指向文档切块，作为「这条指标定义/验收出自哪一段」的证据。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("rq_doc_metric_link")
public class RqDocMetricLink extends BaseEntity {

    private Long documentId;

    private Integer docVersion;

    private Long metricId;

    /** defines / uses / acceptance */
    private String relationType;

    private Long evidenceChunkId;

    @TableLogic
    private Integer deleted;
}
