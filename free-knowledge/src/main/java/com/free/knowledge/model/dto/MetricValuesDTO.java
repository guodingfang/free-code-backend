package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "指标值查询")
public class MetricValuesDTO {

    @Schema(description = "指标 code；缺省返回陕西新能源首页 4 个指标")
    private List<String> codes;

    @Schema(description = "取数基准日 yyyy-MM-dd；缺省为昨天")
    private String nowSubDate;
}
