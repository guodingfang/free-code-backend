package com.free.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.system.mapper.StatVisitMapper;
import com.free.system.mapper.SysUserMapper;
import com.free.system.model.entity.StatVisit;
import com.free.system.model.entity.SysUser;
import com.free.system.model.vo.DashboardStatsVO;
import com.free.system.model.vo.VisitTrendVO;
import com.free.system.service.DashboardService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
public class DashboardServiceImpl implements DashboardService {

    private final SysUserMapper userMapper;
    private final StatVisitMapper visitMapper;

    @Override
    public DashboardStatsVO stats() {
        // 用户数（本库）
        long userCount = userMapper.selectCount(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getDeleted, 0)
        );

        // 页面/模板统计属于 free-page 服务，此处暂返回 0
        // 后续通过 OpenFeign 调用 free-page 服务获取，或在 M5 阶段补充跨服务调用
        long pageCount = 0;
        long publishedCount = 0;
        long templateCount = 0;

        // 今日访问
        StatVisit todayVisit = visitMapper.selectById(LocalDate.now());
        int todayVisits = todayVisit != null ? todayVisit.getVisits() : 0;

        // 总访问
        List<StatVisit> allVisits = visitMapper.selectList(null);
        long totalVisits = allVisits.stream().mapToLong(v -> v.getVisits() != null ? v.getVisits() : 0).sum();

        return DashboardStatsVO.builder()
                .pageCount(pageCount)
                .publishedCount(publishedCount)
                .templateCount(templateCount)
                .userCount(userCount)
                .todayVisits(todayVisits)
                .totalVisits(totalVisits)
                .build();
    }

    @Override
    public List<VisitTrendVO> trend(Integer days) {
        if (days == null || days <= 0) days = 30;
        LocalDate startDate = LocalDate.now().minusDays(days - 1);

        List<StatVisit> visits = visitMapper.selectList(
                new LambdaQueryWrapper<StatVisit>()
                        .ge(StatVisit::getDate, startDate)
                        .orderByAsc(StatVisit::getDate)
        );

        List<VisitTrendVO> result = new ArrayList<>();
        for (StatVisit v : visits) {
            result.add(VisitTrendVO.builder()
                    .date(v.getDate().toString())
                    .visits(v.getVisits() != null ? v.getVisits() : 0)
                    .build());
        }
        return result;
    }

    @Override
    public void recordVisit() {
        LocalDate today = LocalDate.now();
        StatVisit visit = visitMapper.selectById(today);
        if (visit == null) {
            visit = new StatVisit();
            visit.setDate(today);
            visit.setVisits(1);
            visit.setUpdatedAt(LocalDateTime.now());
            visitMapper.insert(visit);
        } else {
            visit.setVisits(visit.getVisits() + 1);
            visit.setUpdatedAt(LocalDateTime.now());
            visitMapper.updateById(visit);
        }
    }
}
