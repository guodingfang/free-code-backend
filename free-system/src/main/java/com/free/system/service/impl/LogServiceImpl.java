package com.free.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.core.PageResult;
import com.free.system.mapper.SysLogMapper;
import com.free.system.model.entity.SysLog;
import com.free.system.model.vo.LogVO;
import com.free.system.service.LogService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LogServiceImpl implements LogService {

    private final SysLogMapper logMapper;

    @Override
    public PageResult<LogVO> list(Integer page, Integer pageSize, String keyword, String action) {
        Page<SysLog> pageParam = new Page<>(page != null ? page : 1, pageSize != null ? pageSize : 10);

        LambdaQueryWrapper<SysLog> wrapper = new LambdaQueryWrapper<SysLog>()
                .and(StringUtils.hasText(keyword), w -> w
                        .like(SysLog::getDetail, keyword)
                        .or()
                        .like(SysLog::getOperator, keyword))
                .eq(StringUtils.hasText(action), SysLog::getAction, action)
                .orderByDesc(SysLog::getCreatedAt);

        Page<SysLog> result = logMapper.selectPage(pageParam, wrapper);

        List<LogVO> voList = result.getRecords().stream().map(log -> LogVO.builder()
                .id(String.valueOf(log.getId()))
                .operatorId(log.getOperatorId() != null ? String.valueOf(log.getOperatorId()) : null)
                .operator(log.getOperator())
                .action(log.getAction())
                .actionLabel(log.getActionLabel())
                .targetType(log.getTargetType())
                .targetId(log.getTargetId())
                .detail(log.getDetail())
                .ip(log.getIp())
                .createdAt(log.getCreatedAt())
                .build()
        ).collect(Collectors.toList());

        return PageResult.of(voList, result.getTotal());
    }
}
