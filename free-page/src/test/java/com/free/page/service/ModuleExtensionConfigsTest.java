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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 模块级扩展能力默认配置（extensionConfigs）：原样存取、不解析内部结构、
 * update 不传不改 / 显式 {} 清空、存量 NULL 读取按 {}。
 */
@ExtendWith(MockitoExtension.class)
class ModuleExtensionConfigsTest {

    @Mock private PgModuleMapper moduleMapper;
    @Mock private PgModuleVariableMapper moduleVariableMapper;
    @Mock private PgModuleDataSourceMapper moduleDataSourceMapper;
    @Mock private PgModuleDictMapper moduleDictMapper;
    @Mock private PgPageMapper pageMapper;
    @Mock private MaterialSpaceService materialSpaceService;
    @Mock private StyleSetService styleSetService;
    @Mock private ModuleConverter moduleConverter;

    @InjectMocks private ModuleServiceImpl service;

    private PgModule module(Long id, Map<String, Object> extensionConfigs) {
        PgModule module = new PgModule();
        module.setId(id);
        module.setCode("newEnergyShanxi");
        module.setName("新能源-山西");
        module.setStatus(1);
        module.setExtensionConfigs(extensionConfigs);
        return module;
    }

    private void stubVO(PgModule entity) {
        when(moduleConverter.toVO(entity)).thenReturn(ModuleVO.builder().id("10").build());
        when(materialSpaceService.spaceIdsForModule(entity.getId())).thenReturn(List.of());
    }

    /** 与前端清单相同的结构：能力 id → 自由 JSON（segments 为对象数组） */
    private Map<String, Object> dateSwitchConfigs() {
        Map<String, Object> segment2026 = new LinkedHashMap<>();
        segment2026.put("id", "seg_2026");
        segment2026.put("label", "2026 年");
        segment2026.put("start", "2026-01-01");
        segment2026.put("end", "2026-12-31");
        Map<String, Object> dateSwitch = new LinkedHashMap<>();
        dateSwitch.put("segments", List.of(segment2026));
        Map<String, Object> configs = new LinkedHashMap<>();
        configs.put("date-switch", dateSwitch);
        return configs;
    }

    @Test
    void createStoresRawConfigsIncludingUnknownCapabilityIds() {
        when(moduleMapper.selectCount(any())).thenReturn(0L);
        when(moduleMapper.insert(any(PgModule.class))).thenReturn(1);
        when(moduleConverter.toVO(any())).thenReturn(ModuleVO.builder().id("10").build());
        when(materialSpaceService.spaceIdsForModule(any())).thenReturn(List.of());
        Map<String, Object> configs = dateSwitchConfigs();
        configs.put("unknown-cap", Map.of("anything", List.of(1, "x", true)));
        ModuleCreateDTO dto = new ModuleCreateDTO();
        dto.setCode("newEnergyShanxi");
        dto.setName("新能源-山西");
        dto.setExtensionConfigs(configs);

        service.create(dto);

        ArgumentCaptor<PgModule> captor = ArgumentCaptor.forClass(PgModule.class);
        verify(moduleMapper).insert(captor.capture());
        assertThat(captor.getValue().getExtensionConfigs()).containsOnlyKeys("date-switch", "unknown-cap");
        assertThat(captor.getValue().getExtensionConfigs().get("date-switch"))
                .isEqualTo(configs.get("date-switch"));
        assertThat(captor.getValue().getExtensionConfigs().get("unknown-cap"))
                .isEqualTo(configs.get("unknown-cap"));
    }

    @Test
    void createWithoutConfigsStoresEmptyObject() {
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
        assertThat(captor.getValue().getExtensionConfigs()).isNotNull().isEmpty();
    }

    @Test
    void updateWithoutConfigsKeepsExistingValue() {
        PgModule entity = module(10L, dateSwitchConfigs());
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        stubVO(entity);
        ModuleCreateDTO dto = new ModuleCreateDTO();

        service.update(10L, dto);

        assertThat(entity.getExtensionConfigs()).isEqualTo(dateSwitchConfigs());
        verify(moduleMapper).updateById(entity);
    }

    @Test
    void updateWithEmptyObjectClearsConfigs() {
        PgModule entity = module(10L, dateSwitchConfigs());
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        stubVO(entity);
        ModuleCreateDTO dto = new ModuleCreateDTO();
        dto.setExtensionConfigs(new LinkedHashMap<>());

        service.update(10L, dto);

        assertThat(entity.getExtensionConfigs()).isNotNull().isEmpty();
        verify(moduleMapper).updateById(entity);
    }

    @Test
    void updateReplacesWholeConfigsRaw() {
        PgModule entity = module(10L, dateSwitchConfigs());
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        stubVO(entity);
        Map<String, Object> replacement = new LinkedHashMap<>();
        replacement.put("date-switch", Map.of("segments", List.of()));
        ModuleCreateDTO dto = new ModuleCreateDTO();
        dto.setExtensionConfigs(replacement);

        service.update(10L, dto);

        assertThat(entity.getExtensionConfigs()).isEqualTo(replacement);
        verify(moduleMapper).updateById(entity);
    }

    @Test
    void readTreatsLegacyNullAsEmptyObject() {
        PgModule entity = module(10L, null);
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        when(moduleConverter.toVO(entity)).thenReturn(ModuleVO.builder().id("10").build());
        when(materialSpaceService.spaceIdsForModule(10L)).thenReturn(List.of());

        ModuleVO result = service.getById(10L);

        assertThat(result.getExtensionConfigs()).isNotNull().isEmpty();
    }

    @Test
    void readReturnsNestedConfigsRaw() {
        PgModule entity = module(10L, dateSwitchConfigs());
        when(moduleMapper.selectById(10L)).thenReturn(entity);
        when(moduleConverter.toVO(entity)).thenReturn(ModuleVO.builder().id("10").build());
        when(materialSpaceService.spaceIdsForModule(10L)).thenReturn(List.of());

        ModuleVO result = service.getById(10L);

        assertThat(result.getExtensionConfigs()).isEqualTo(dateSwitchConfigs());
    }
}
