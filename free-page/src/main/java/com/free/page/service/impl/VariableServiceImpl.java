package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.page.mapper.PgVariableMapper;
import com.free.page.model.dto.VariableCreateDTO;
import com.free.page.model.dto.VariableUpdateDTO;
import com.free.page.model.entity.PgVariable;
import com.free.page.service.VariableService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class VariableServiceImpl implements VariableService {

    private final PgVariableMapper mapper;

    @Override
    public PageResult<PgVariable> list(Integer page, Integer pageSize, String keyword, Long moduleId) {
        Page<PgVariable> pageParam = new Page<>(page != null ? page : 1, pageSize != null ? pageSize : 10);
        LambdaQueryWrapper<PgVariable> wrapper = new LambdaQueryWrapper<PgVariable>()
                .like(keyword != null && !keyword.isEmpty(), PgVariable::getName, keyword)
                .eq(moduleId != null, PgVariable::getModuleId, moduleId)
                .orderByDesc(PgVariable::getUpdatedAt);
        Page<PgVariable> result = mapper.selectPage(pageParam, wrapper);
        return PageResult.of(result.getRecords(), result.getTotal());
    }

    @Override
    public PgVariable create(VariableCreateDTO dto) {
        PgVariable entity = new PgVariable();
        BeanUtils.copyProperties(dto, entity);
        mapper.insert(entity);
        return entity;
    }

    @Override
    public PgVariable getById(Long id) {
        PgVariable entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "变量不存在");
        return entity;
    }

    @Override
    public PgVariable update(VariableUpdateDTO dto) {
        PgVariable entity = mapper.selectById(dto.getId());
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "变量不存在");
        BeanUtils.copyProperties(dto, entity);
        mapper.updateById(entity);
        return entity;
    }

    @Override
    public void delete(Long id) {
        PgVariable entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "变量不存在");
        mapper.deleteById(id);
    }
}
