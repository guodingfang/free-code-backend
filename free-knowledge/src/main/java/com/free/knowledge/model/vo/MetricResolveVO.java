package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "指标解析结果（供 AI 注入）")
public class MetricResolveVO {

    private Long id;

    private String code;

    private String name;

    private String definition;

    private String unit;

    private String calcMode;

    private String granularity;

    private List<String> dimensions;

    /** 绑定的数据源 code（只取 code，不带契约） */
    private List<String> dataSourceCodes;
}
