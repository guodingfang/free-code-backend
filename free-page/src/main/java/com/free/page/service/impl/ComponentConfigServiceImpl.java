package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.page.mapper.PgComponentConfigMapper;
import com.free.page.model.entity.PgComponentConfig;
import com.free.page.service.ComponentConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class ComponentConfigServiceImpl implements ComponentConfigService {

    private final PgComponentConfigMapper mapper;

    @Override
    public List<PgComponentConfig> list() {
        return mapper.selectList(
                new LambdaQueryWrapper<PgComponentConfig>()
                        .orderByAsc(PgComponentConfig::getSort)
                        .orderByAsc(PgComponentConfig::getId)
        );
    }

    @Override
    public PgComponentConfig update(Long id, PgComponentConfig config) {
        PgComponentConfig existing = mapper.selectById(id);
        if (existing == null) throw new BusinessException(ResultCode.NOT_FOUND, "组件配置不存在");

        if (config.getName() != null) existing.setName(config.getName());
        if (config.getGroupName() != null) existing.setGroupName(config.getGroupName());
        if (config.getSort() != null) existing.setSort(config.getSort());
        if (config.getDisabled() != null) existing.setDisabled(config.getDisabled());
        if (config.getChildTypes() != null) existing.setChildTypes(config.getChildTypes());
        if (config.getDefaultConfig() != null) existing.setDefaultConfig(config.getDefaultConfig());
        mapper.updateById(existing);

        return existing;
    }
}
