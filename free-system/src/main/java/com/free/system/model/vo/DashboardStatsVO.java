package com.free.system.model.vo;

import lombok.Builder;
import lombok.Data;

/**
 * 看板统计视图对象
 */
@Data
@Builder
public class DashboardStatsVO {

    private long pageCount;
    private long publishedCount;
    private long templateCount;
    private long userCount;
    private int todayVisits;
    private long totalVisits;
}
