package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.page.mapper.PgModuleDataSourceMapper;
import com.free.page.mapper.PgModuleDictMapper;
import com.free.page.mapper.PgModuleMapper;
import com.free.page.mapper.PgModuleVariableMapper;
import com.free.page.model.dto.ModuleCreateDTO;
import com.free.page.model.entity.PgModule;
import com.free.page.model.entity.PgModuleDataSource;
import com.free.page.model.entity.PgModuleDict;
import com.free.page.model.entity.PgModuleVariable;
import com.free.page.model.vo.ModuleVO;
import com.free.page.service.ModuleService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ModuleServiceImpl implements ModuleService {

    private final PgModuleMapper moduleMapper;
    private final PgModuleVariableMapper moduleVariableMapper;
    private final PgModuleDataSourceMapper moduleDataSourceMapper;
    private final PgModuleDictMapper moduleDictMapper;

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
        module.setInterceptors(dto.getInterceptors());
        moduleMapper.insert(module);

        return toVO(module);
    }

    @Override
    public ModuleVO getById(Long id) {
        ModuleVO module = getByIdOrNull(id);
        if (module == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模块不存在");
        }
        return module;
    }

    @Override
    public ModuleVO getByIdOrNull(Long id) {
        if (id == null) {
            return null;
        }
        PgModule module = moduleMapper.selectById(id);
        return module != null ? toVO(module) : null;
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
        if (dto.getInterceptors() != null) module.setInterceptors(dto.getInterceptors());
        moduleMapper.updateById(module);

        return toVO(module);
    }

    @Override
    @Transactional
    public void delete(Long id) {
        PgModule module = moduleMapper.selectById(id);
        if (module == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模块不存在");
        }
        // 关联表物理清理；模块本身仍逻辑删除
        moduleVariableMapper.delete(new LambdaQueryWrapper<PgModuleVariable>()
                .eq(PgModuleVariable::getModuleId, id));
        moduleDataSourceMapper.delete(new LambdaQueryWrapper<PgModuleDataSource>()
                .eq(PgModuleDataSource::getModuleId, id));
        moduleDictMapper.delete(new LambdaQueryWrapper<PgModuleDict>()
                .eq(PgModuleDict::getModuleId, id));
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
                .interceptors(m.getInterceptors())
                .createdAt(m.getCreatedAt())
                .updatedAt(m.getUpdatedAt())
                .build();
    }
}
