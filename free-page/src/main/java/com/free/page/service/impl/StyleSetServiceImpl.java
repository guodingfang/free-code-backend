package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.page.mapper.PgStyleSetMapper;
import com.free.page.model.dto.StyleSetCreateDTO;
import com.free.page.model.dto.StyleSetUpdateDTO;
import com.free.page.model.entity.PgStyleSet;
import com.free.page.service.StyleSetService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class StyleSetServiceImpl implements StyleSetService {

    private final PgStyleSetMapper mapper;

    @Override
    public List<PgStyleSet> list() {
        return mapper.selectList(
                new LambdaQueryWrapper<PgStyleSet>().orderByAsc(PgStyleSet::getId)
        );
    }

    @Override
    public PgStyleSet create(StyleSetCreateDTO dto) {
        PgStyleSet entity = new PgStyleSet();
        BeanUtils.copyProperties(dto, entity);
        mapper.insert(entity);
        return entity;
    }

    @Override
    public PgStyleSet getById(Long id) {
        PgStyleSet entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "样式集不存在");
        return entity;
    }

    @Override
    public PgStyleSet update(StyleSetUpdateDTO dto) {
        PgStyleSet entity = mapper.selectById(dto.getId());
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "样式集不存在");
        BeanUtils.copyProperties(dto, entity);
        mapper.updateById(entity);
        return entity;
    }

    @Override
    public void delete(Long id) {
        PgStyleSet entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "样式集不存在");
        mapper.deleteById(id);
    }
}
