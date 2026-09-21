package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.page.mapper.PgDataSourceMapper;
import com.free.page.model.dto.DataSourceCreateDTO;
import com.free.page.model.dto.DataSourceUpdateDTO;
import com.free.page.model.entity.PgDataSource;
import com.free.page.service.DataSourceService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class DataSourceServiceImpl implements DataSourceService {

    private final PgDataSourceMapper mapper;

    @Override
    public PageResult<PgDataSource> list(Integer page, Integer pageSize, String keyword, Long moduleId) {
        Page<PgDataSource> pageParam = new Page<>(page != null ? page : 1, pageSize != null ? pageSize : 10);
        LambdaQueryWrapper<PgDataSource> wrapper = new LambdaQueryWrapper<PgDataSource>()
                .like(keyword != null && !keyword.isEmpty(), PgDataSource::getName, keyword)
                .eq(moduleId != null, PgDataSource::getModuleId, moduleId)
                .orderByDesc(PgDataSource::getUpdatedAt);
        Page<PgDataSource> result = mapper.selectPage(pageParam, wrapper);
        return PageResult.of(result.getRecords(), result.getTotal());
    }

    @Override
    public PgDataSource create(DataSourceCreateDTO dto) {
        PgDataSource entity = new PgDataSource();
        BeanUtils.copyProperties(dto, entity);
        mapper.insert(entity);
        return entity;
    }

    @Override
    public PgDataSource getById(Long id) {
        PgDataSource entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "数据源不存在");
        return entity;
    }

    @Override
    public PgDataSource update(DataSourceUpdateDTO dto) {
        PgDataSource entity = mapper.selectById(dto.getId());
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "数据源不存在");
        BeanUtils.copyProperties(dto, entity);
        mapper.updateById(entity);
        return entity;
    }

    @Override
    public void delete(Long id) {
        PgDataSource entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "数据源不存在");
        mapper.deleteById(id);
    }
}
