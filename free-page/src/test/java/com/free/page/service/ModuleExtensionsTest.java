package com.free.page.service;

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
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 模块扩展能力（extensions）：写入去重 / 忽略空值、不校验能力是否安装、
 * update 不传不改 / 显式 [] 清空、存量 NULL 读取按 []。
 */
@ExtendWith(MockitoExtension.class)
class ModuleExtensionsTest {

    @Mock private PgModuleMapper moduleMapper;
    @Mock private PgModuleVariableMapper moduleVariableMapper;
    @Mock private PgModuleDataSourceMapper moduleDataSourceMapper;
    @Mock private PgModuleDictMapper moduleDictMapper;
    @Mock private PgPageMapper pageMapper;
    @Mock private MaterialSpaceService materialSpaceService;
    @Mock private StyleSetService styleSetService;
    @Mock private ModuleConverter moduleConverter;

    @InjectMocks private ModuleServiceImpl service;

    private PgModule module(Long id, List<String> extensions) {
        PgModule module = new PgModule();
        module.setId(id);
        module.setCode("newEnergyShanxi");
        module.setName("新能源-山西");
        module.setStatus(1);
        module.setExtensions(extensions);
        return module;
    }

    private void stubVO(PgModule entity) {
        when(moduleConverter.toVO(entity)).thenReturn(ModuleVO.builder().id("10").build());
        when(materialSpaceService.spaceIdsForModule(entity.getId())).thenReturn(List.of());
    }

    @Test
    void createNormalizesExtensionsAndAcceptsUnknownIds() {
        when(moduleMapper.selectCount(any())).thenReturn(0L);
        when(moduleMapper.insert(any(PgModule.class))).thenReturn(1);
        when(moduleConverter.toVO(any())).thenReturn(ModuleVO.builder().id("10").build());
        when(materialSpaceService.spaceIdsForModule(any())).thenReturn(List.of());
        ModuleCreateDTO dto = new ModuleCreateDTO();
        dto.setCode("newEnergyShanxi");
        dto.setName("新能源-山西");
        dto.setExtensions(Arrays.asList("date-switch", "", null, "date-switch", " future-cap ", "future-cap"));

        service.create(dto);

        ArgumentCaptor<PgModule> captor = ArgumentCaptor.forClass(PgModule.class);
        verify(moduleMapper).insert(captor.capture());
        assertThat(captor.getValue().getExtensions())
                .containsExactly("date-switch", "future-cap");
    }

    @Test
    void createWithoutExtensionsStoresEmptyArray() {
        when(moduleMapper.selectCount(any())).thenReturn(0L);
        when(moduleMapper.insert(any(PgModule.class))).thenReturn(1);
        when(moduleConverter.toVO(any())).thenReturn(ModuleVO.builder().id("10").build());
        when(materialSpaceService.spaceIdsForModule(any())).thenReturn(List.of());
        ModuleCreateDTO dto = new ModuleCreateDTO();
        dto.setCode("newEnergyShanxi");
        dto.setName("新能源-山西");

        service.create(dto);

        ArgumentCaptor<PgModule> captor = ArgumentCaptor.forClass(PgModule.class);
        verify(moduleMapper).insert(captor.capture());
        assertThat(captor.getValue().getExtensions()).isEmpty();
    }

    @Test
    void updateWithoutExtensionsKeepsExistingValue() {
        PgModule entity = module(10L, List.of("date-switch"));
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        stubVO(entity);
        ModuleCreateDTO dto = new ModuleCreateDTO();

        service.update(10L, dto);

        assertThat(entity.getExtensions()).containsExactly("date-switch");
        verify(moduleMapper).updateById(entity);
    }

    @Test
    void updateWithEmptyArrayClearsExtensions() {
        PgModule entity = module(10L, List.of("date-switch"));
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        stubVO(entity);
        ModuleCreateDTO dto = new ModuleCreateDTO();
        dto.setExtensions(List.of());

        service.update(10L, dto);

        assertThat(entity.getExtensions()).isEmpty();
        verify(moduleMapper).updateById(entity);
    }

    @Test
    void updateNormalizesExtensions() {
        PgModule entity = module(10L, List.of("date-switch"));
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        stubVO(entity);
        ModuleCreateDTO dto = new ModuleCreateDTO();
        dto.setExtensions(Arrays.asList("new-cap", "new-cap", " ", "date-switch"));

        service.update(10L, dto);

        assertThat(entity.getExtensions()).containsExactly("new-cap", "date-switch");
    }

    @Test
    void readTreatsLegacyNullAsEmptyArray() {
        PgModule entity = module(10L, null);
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        when(moduleConverter.toVO(entity)).thenReturn(ModuleVO.builder().id("10").build());
        when(materialSpaceService.spaceIdsForModule(10L)).thenReturn(List.of());

        ModuleVO result = service.getById(10L);

        assertThat(result.getExtensions()).isEmpty();
    }

    @Test
    void readReturnsEnabledExtensions() {
        PgModule entity = module(10L, List.of("date-switch"));
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        when(moduleConverter.toVO(entity)).thenReturn(ModuleVO.builder().id("10").build());
        when(materialSpaceService.spaceIdsForModule(10L)).thenReturn(List.of());

        ModuleVO result = service.getById(10L);

        assertThat(result.getExtensions()).containsExactly("date-switch");
    }
}
