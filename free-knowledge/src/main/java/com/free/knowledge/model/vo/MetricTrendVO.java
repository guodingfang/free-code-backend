package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.NoArgsConstructor;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@Schema(description = "指标趋势")
public class MetricTrendVO {

    private String code;
    private String name;
    private String unit;
    private List<Point> points;
    private Boolean stale;
    private LocalDateTime asOf;

    @Data
    @Builder
    public static class Point {
        private String date;
        private String totalRevenue;
        private String mediumLongRevenue;
        private String spotGoodsRevenue;
    }
}
