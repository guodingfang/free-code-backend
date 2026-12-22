package com.free.page.service;

import com.free.common.exception.BusinessException;
import com.free.page.convert.ModuleConverter;
import com.free.page.mapper.PgModuleDataSourceMapper;
import com.free.page.mapper.PgModuleDictMapper;
import com.free.page.mapper.PgModuleMapper;
import com.free.page.mapper.PgModuleVariableMapper;
import com.free.page.mapper.PgPageMapper;
import com.free.page.model.entity.PgModule;
import com.free.page.model.entity.PgStyleSet;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 模块关联样式集（原子全量替换）：校验样式集存在、去重保序、返回更新后的模块。
 */
@ExtendWith(MockitoExtension.class)
class ModuleStyleSetTest {

    @Mock private PgModuleMapper moduleMapper;
    @Mock private PgModuleVariableMapper moduleVariableMapper;
    @Mock private PgModuleDataSourceMapper moduleDataSourceMapper;
    @Mock private PgModuleDictMapper moduleDictMapper;
    @Mock private PgPageMapper pageMapper;
    @Mock private MaterialSpaceService materialSpaceService;
    @Mock private StyleSetService styleSetService;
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

    private PgStyleSet styleSet(long id) {
        PgStyleSet styleSet = new PgStyleSet();
        styleSet.setId(id);
        return styleSet;
    }

    @Test
    void setStyleSetsReplacesAtomicallyAndPreservesOrder() {
        PgModule entity = module(10L);
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        when(styleSetService.listByIds(List.of(2L, 1L)))
                .thenReturn(List.of(styleSet(2L), styleSet(1L)));
        ModuleVO vo = ModuleVO.builder().id("10").build();
        when(moduleConverter.toVO(entity)).thenReturn(vo);
        when(materialSpaceService.spaceIdsForModule(10L)).thenReturn(List.of());

        service.setStyleSets(10L, List.of("2", "1", "2"));

        assertThat(entity.getStyleSetIds()).containsExactly(2L, 1L);
        verify(moduleMapper).updateById(entity);
    }

    @Test
    void unknownStyleSetIsRejected() {
        PgModule entity = module(10L);
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        when(styleSetService.listByIds(List.of(2L, 999L))).thenReturn(List.of(styleSet(2L)));

        assertThatThrownBy(() -> service.setStyleSets(10L, List.of("2", "999")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("999");
        verify(moduleMapper, never()).updateById(any(PgModule.class));
    }

    @Test
    void invalidStyleSetIdIsParamError() {
        PgModule entity = module(10L);
        when(moduleMapper.selectById(10L)).thenReturn(entity);

        assertThatThrownBy(() -> service.setStyleSets(10L, List.of("abc")))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1001);
    }

    @Test
    void unknownModuleIsNotFound() {
        when(moduleMapper.selectById(404L)).thenReturn(null);

        assertThatThrownBy(() -> service.setStyleSets(404L, List.of("1")))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1100);
    }
}
