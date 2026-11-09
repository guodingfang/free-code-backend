package com.free.knowledge.service;

import com.free.common.core.PageResult;
import com.free.knowledge.model.dto.MetricCreateDTO;
import com.free.knowledge.model.dto.MetricDataSourceLinkDTO;
import com.free.knowledge.model.dto.MetricListDTO;
import com.free.knowledge.model.dto.MetricResolveDTO;
import com.free.knowledge.model.dto.MetricUpdateDTO;
import com.free.knowledge.model.vo.MetricDataSourceVO;
import com.free.knowledge.model.vo.MetricDetailVO;
import com.free.knowledge.model.vo.MetricResolveVO;
import com.free.knowledge.model.vo.MetricVO;

import java.util.List;

public interface MetricService {

    PageResult<MetricVO> list(MetricListDTO dto);

    MetricVO create(MetricCreateDTO dto, Long userId, String username);

    MetricVO update(MetricUpdateDTO dto);

    MetricDetailVO detail(Long id);

    void delete(Long id);

    MetricDataSourceVO bindDataSource(MetricDataSourceLinkDTO dto);

    /** 幂等解绑；按 id 或 (metricId, dataSourceId, env) 定位 */
    void unbindDataSource(MetricDataSourceLinkDTO dto);

    List<MetricDataSourceVO> listDataSources(Long metricId);

    /** 内部接口：按 code 列表或关键词解析指标定义（只返回 active） */
    List<MetricResolveVO> resolve(MetricResolveDTO dto);
}
