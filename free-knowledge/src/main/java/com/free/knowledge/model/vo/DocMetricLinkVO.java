package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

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

    private LocalDateTime createdAt;
}
