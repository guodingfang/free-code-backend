package com.free.system.controller;

import com.free.common.core.R;
import com.free.system.model.vo.DashboardStatsVO;
import com.free.system.model.vo.VisitTrendVO;
import com.free.system.service.DashboardService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "看板统计", description = "首页统计数据和访问趋势")
@RestController
@RequestMapping("/api/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private final DashboardService dashboardService;

    @Operation(summary = "看板统计", description = "获取页面数、用户数、今日访问等汇总数据")
    @GetMapping("/stats")
    public R<DashboardStatsVO> stats() {
        return R.ok(dashboardService.stats());
    }

    @Operation(summary = "访问趋势", description = "获取指定天数内的每日访问量趋势")
    @GetMapping("/trend")
    public R<List<VisitTrendVO>> trend(
            @Parameter(description = "查询天数，默认30") @RequestParam(defaultValue = "30") Integer days) {
        return R.ok(dashboardService.trend(days));
    }

    @Operation(summary = "上报访问", description = "记录一次页面访问，用于统计")
    @PostMapping("/visit")
    public R<Void> visit() {
        dashboardService.recordVisit();
        return R.ok();
    }
}
