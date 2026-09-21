package com.free.system.service;

import com.free.system.model.vo.DashboardStatsVO;
import com.free.system.model.vo.VisitTrendVO;

import java.util.List;

/**
 * 看板服务
 */
public interface DashboardService {

    /**
     * 看板统计
     */
    DashboardStatsVO stats();

    /**
     * 访问趋势
     */
    List<VisitTrendVO> trend(Integer days);

    /**
     * 上报访问
     */
    void recordVisit();
}
