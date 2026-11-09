package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Schema(description = "文档与指标关联")
public class DocMetricLinkVO {

    private Long id;

    private Long documentId;

    private Integer docVersion;

    private Long metricId;

    private String metricCode;

    private String metricName;

    private String relationType;

    private Long evidenceChunkId;

    /** 自动匹配置信度 0–1；人工关联为空 */
    private BigDecimal confidence;

    /** manual / auto */
    private String source;

    /** suggested / confirmed / rejected */
    private String status;

    private LocalDateTime createdAt;
}
