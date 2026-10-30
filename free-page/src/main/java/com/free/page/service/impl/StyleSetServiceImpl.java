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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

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
    public List<PgStyleSet> listByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return new ArrayList<>();
        }
        List<Long> queryIds = ids.stream()
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        if (queryIds.isEmpty()) {
            return new ArrayList<>();
        }
        Map<Long, PgStyleSet> byId = new HashMap<>();
        for (PgStyleSet styleSet : mapper.selectBatchIds(queryIds)) {
            byId.put(styleSet.getId(), styleSet);
        }
        // 顺序与重复项都沿用 module.styleSetIds，不排序、不去重
        List<PgStyleSet> result = new ArrayList<>(ids.size());
        for (Long id : ids) {
            PgStyleSet styleSet = id != null ? byId.get(id) : null;
            if (styleSet != null) {
                result.add(styleSet);
            }
        }
        return result;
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
        // 部分更新：只覆盖请求体中显式传入的字段，避免把未传字段置空
        if (dto.getCode() != null) entity.setCode(dto.getCode());
        if (dto.getName() != null) entity.setName(dto.getName());
        if (dto.getDescription() != null) entity.setDescription(dto.getDescription());
        if (dto.getStatus() != null) entity.setStatus(dto.getStatus());
        if (dto.getTokens() != null) entity.setTokens(dto.getTokens());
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
