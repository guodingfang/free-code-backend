package com.free.knowledge.model.entity;

import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;

/**
 * 待建指标候选（rq_metric_suggestion）。
 * <p>
 * 文档导入 / 重建时从正文抽取，只作为「建议」，不会自动创建指标；
 * 人工一键创建后 status=created 并回填 metric_id。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("rq_metric_suggestion")
public class RqMetricSuggestion extends BaseEntity {

    private Long documentId;

    private Integer docVersion;

    private Long chunkId;

    /** 候选指标名（原文） */
    private String name;

    /** 归一化名称，文档内去重与唯一索引使用 */
    private String normalizedName;

    /** 根据后缀猜测的单位 */
    private String unitHint;

    /** 证据上下文 */
    private String definitionSnippet;

    private BigDecimal confidence;

    /** 同一文档内出现次数 */
    private Integer frequency;

    /** pending / created / ignored */
    private String status;

    /** created 后指向 rq_metric.id */
    private Long metricId;

    /** manual / auto */
    private String source;

    @TableLogic
    private Integer deleted;
}
