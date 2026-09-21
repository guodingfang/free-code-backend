package com.free.system.model.vo;

import lombok.Builder;
import lombok.Data;

/**
 * 访问趋势视图对象
 */
@Data
@Builder
public class VisitTrendVO {

    private String date;
    private int visits;
}
