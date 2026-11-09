package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Schema(description = "待建指标候选")
public class MetricSuggestionVO {

    private Long id;

    private Long documentId;

    private String documentTitle;

    private Integer docVersion;

    private Long chunkId;

    private String name;

    private String unitHint;

    private String definitionSnippet;

    private BigDecimal confidence;

    private Integer frequency;

    /** pending / created / ignored */
    private String status;

    private Long metricId;

    private LocalDateTime createdAt;
}
