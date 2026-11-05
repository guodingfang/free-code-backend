package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Schema(description = "指标")
public class MetricVO {

    private Long id;

    private String code;

    private String name;

    private String definition;

    private String unit;

    private String calcMode;

    private String formulaRef;

    private String granularity;

    private List<String> dimensions;

    private Long moduleId;

    private Long ownerId;

    private String ownerName;

    private String status;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
