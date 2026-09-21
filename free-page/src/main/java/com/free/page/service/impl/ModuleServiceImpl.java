package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.page.mapper.PgModuleMapper;
import com.free.page.model.dto.ModuleCreateDTO;
import com.free.page.model.entity.PgModule;
import com.free.page.model.vo.ModuleVO;
import com.free.page.service.ModuleService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ModuleServiceImpl implements ModuleService {

    private final PgModuleMapper moduleMapper;

    @Override
    public List<ModuleVO> list() {
        List<PgModule> modules = moduleMapper.selectList(
                new LambdaQueryWrapper<PgModule>()
                        .orderByAsc(PgModule::getId)
        );
        return modules.stream().map(this::toVO).collect(Collectors.toList());
    }

    @Override
    public ModuleVO create(ModuleCreateDTO dto) {
        Long count = moduleMapper.selectCount(
                new LambdaQueryWrapper<PgModule>().eq(PgModule::getCode, dto.getCode())
        );
        if (count > 0) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "模块编码已存在");
        }

        PgModule module = new PgModule();
        module.setCode(dto.getCode());
        module.setName(dto.getName());
        module.setDescription(dto.getDescription());
        module.setStatus(dto.getStatus() != null ? dto.getStatus() : 1);
        module.setLeader(dto.getLeader());
        module.setIcon(dto.getIcon());
        module.setEnvs(dto.getEnvs());
        module.setStyleSetIds(dto.getStyleSetIds());
        module.setDefaultDictScopes(dto.getDefaultDictScopes());
        moduleMapper.insert(module);

        return toVO(module);
    }

    @Override
    public ModuleVO getById(Long id) {
        PgModule module = moduleMapper.selectById(id);
        if (module == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模块不存在");
        }
        return toVO(module);
    }

    @Override
    public ModuleVO update(Long id, ModuleCreateDTO dto) {
        PgModule module = moduleMapper.selectById(id);
        if (module == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模块不存在");
        }
        if (dto.getCode() != null) module.setCode(dto.getCode());
        if (dto.getName() != null) module.setName(dto.getName());
        if (dto.getDescription() != null) module.setDescription(dto.getDescription());
        if (dto.getStatus() != null) module.setStatus(dto.getStatus());
        if (dto.getLeader() != null) module.setLeader(dto.getLeader());
        if (dto.getIcon() != null) module.setIcon(dto.getIcon());
        if (dto.getEnvs() != null) module.setEnvs(dto.getEnvs());
        if (dto.getStyleSetIds() != null) module.setStyleSetIds(dto.getStyleSetIds());
        if (dto.getDefaultDictScopes() != null) module.setDefaultDictScopes(dto.getDefaultDictScopes());
        moduleMapper.updateById(module);

        return toVO(module);
    }

    @Override
    public void delete(Long id) {
        PgModule module = moduleMapper.selectById(id);
        if (module == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模块不存在");
        }
        moduleMapper.deleteById(id);
    }

    private ModuleVO toVO(PgModule m) {
        return ModuleVO.builder()
                .id(String.valueOf(m.getId()))
                .code(m.getCode())
                .name(m.getName())
                .description(m.getDescription())
                .status(m.getStatus())
                .leader(m.getLeader())
                .icon(m.getIcon())
                .envs(m.getEnvs())
                .styleSetIds(m.getStyleSetIds())
                .defaultDictScopes(m.getDefaultDictScopes())
                .createdAt(m.getCreatedAt())
                .updatedAt(m.getUpdatedAt())
                .build();
    }
}
