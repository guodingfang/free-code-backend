package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.page.mapper.PgDictMapper;
import com.free.page.model.dto.DictCreateDTO;
import com.free.page.model.dto.DictUpdateDTO;
import com.free.page.model.entity.PgDict;
import com.free.page.service.DictService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class DictServiceImpl implements DictService {

    private final PgDictMapper mapper;

    @Override
    public PageResult<PgDict> list(Integer page, Integer pageSize, String keyword, Long moduleId) {
        Page<PgDict> pageParam = new Page<>(page != null ? page : 1, pageSize != null ? pageSize : 10);
        LambdaQueryWrapper<PgDict> wrapper = new LambdaQueryWrapper<PgDict>()
                .like(keyword != null && !keyword.isEmpty(), PgDict::getDictTypeName, keyword)
                .eq(moduleId != null, PgDict::getModuleId, moduleId)
                .orderByDesc(PgDict::getUpdatedAt);
        Page<PgDict> result = mapper.selectPage(pageParam, wrapper);
        return PageResult.of(result.getRecords(), result.getTotal());
    }

    @Override
    public PgDict create(DictCreateDTO dto) {
        PgDict entity = new PgDict();
        BeanUtils.copyProperties(dto, entity);
        mapper.insert(entity);
        return entity;
    }

    @Override
    public PgDict getById(Long id) {
        PgDict entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "字典不存在");
        return entity;
    }

    @Override
    public PgDict update(DictUpdateDTO dto) {
        PgDict entity = mapper.selectById(dto.getId());
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "字典不存在");
        BeanUtils.copyProperties(dto, entity);
        mapper.updateById(entity);
        return entity;
    }

    @Override
    public void delete(Long id) {
        PgDict entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "字典不存在");
        mapper.deleteById(id);
    }
}
