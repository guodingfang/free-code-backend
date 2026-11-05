package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "指标详情，含数据源绑定")
public class MetricDetailVO extends MetricVO {

    private List<MetricDataSourceVO> dataSources;
}
