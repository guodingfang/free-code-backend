package com.free.page.service;

import com.free.common.exception.BusinessException;
import com.free.page.convert.ModuleConverter;
import com.free.page.mapper.PgModuleDataSourceMapper;
import com.free.page.mapper.PgModuleDictMapper;
import com.free.page.mapper.PgModuleMapper;
import com.free.page.mapper.PgModuleVariableMapper;
import com.free.page.mapper.PgPageMapper;
import com.free.page.model.dto.ModuleCreateDTO;
import com.free.page.model.entity.PgModule;
import com.free.page.model.vo.ModuleVO;
import com.free.page.service.impl.ModuleServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 模块 ↔ 物料空间关联：模块详情/保存都带 materialSpaceIds，保存走原子全量替换。
 */
@ExtendWith(MockitoExtension.class)
class ModuleMaterialSpaceTest {

    @Mock private PgModuleMapper moduleMapper;
    @Mock private PgModuleVariableMapper moduleVariableMapper;
    @Mock private PgModuleDataSourceMapper moduleDataSourceMapper;
    @Mock private PgModuleDictMapper moduleDictMapper;
    @Mock private PgPageMapper pageMapper;
    @Mock private MaterialSpaceService materialSpaceService;
    @Mock private ModuleConverter moduleConverter;

    @InjectMocks private ModuleServiceImpl service;

    private PgModule module(Long id) {
        PgModule module = new PgModule();
        module.setId(id);
        module.setCode("newEnergyShaanxi");
        module.setName("新能源-陕西");
        module.setStatus(1);
        return module;
    }

    @Test
    void moduleViewCarriesMaterialSpaceIds() {
        PgModule entity = module(10L);
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        ModuleVO vo = ModuleVO.builder().id("10").build();
        when(moduleConverter.toVO(entity)).thenReturn(vo);
        when(materialSpaceService.spaceIdsForModule(10L)).thenReturn(List.of("5", "6"));

        ModuleVO result = service.getById(10L);

        assertThat(result.getMaterialSpaceIds()).containsExactly("5", "6");
    }

    @Test
    void setMaterialSpacesReplacesAtomicallyAndReturnsUpdatedModule() {
        PgModule entity = module(10L);
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        ModuleVO vo = ModuleVO.builder().id("10").build();
        when(moduleConverter.toVO(entity)).thenReturn(vo);
        when(materialSpaceService.setSpaceIdsForModule(10L, List.of(5L, 6L)))
                .thenReturn(List.of("5", "6"));
        when(materialSpaceService.spaceIdsForModule(10L)).thenReturn(List.of("5", "6"));

        ModuleVO result = service.setMaterialSpaces(10L, List.of("5", "6"));

        verify(materialSpaceService).setSpaceIdsForModule(10L, List.of(5L, 6L));
        assertThat(result.getMaterialSpaceIds()).containsExactly("5", "6");
    }

    @Test
    void updateAcceptsMaterialSpaceIds() {
        PgModule entity = module(10L);
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        when(moduleMapper.updateById(any(PgModule.class))).thenReturn(1);
        ModuleVO vo = ModuleVO.builder().build();
        when(moduleConverter.toVO(entity)).thenReturn(vo);
        when(materialSpaceService.spaceIdsForModule(10L)).thenReturn(List.of("5"));
        ModuleCreateDTO dto = new ModuleCreateDTO();
        dto.setName("新能源-陕西");
        dto.setMaterialSpaceIds(List.of("5"));

        service.update(10L, dto);

        verify(materialSpaceService).setSpaceIdsForModule(10L, List.of(5L));
    }

    @Test
    void invalidSpaceIdIsParamError() {
        PgModule entity = module(10L);
        when(moduleMapper.selectById(10L)).thenReturn(entity);

        assertThatThrownBy(() -> service.setMaterialSpaces(10L, List.of("abc")))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1001);
    }

    @Test
    void unknownModuleIsNotFound() {
        when(moduleMapper.selectById(anyLong())).thenReturn(null);

        assertThatThrownBy(() -> service.setMaterialSpaces(404L, List.of("5")))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1100);
    }
}
