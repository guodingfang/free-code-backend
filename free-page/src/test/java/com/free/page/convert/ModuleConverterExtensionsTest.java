package com.free.page.convert;

import com.free.page.model.entity.PgModule;
import com.free.page.model.vo.ModuleVO;
import com.free.page.model.vo.PublicModuleVO;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 扩展能力在 ModuleVO 与公开模块视图（/pages/published 的 module）之间原样投影。
 */
class ModuleConverterExtensionsTest {

    private final ModuleConverter converter = Mappers.getMapper(ModuleConverter.class);

    @Test
    void moduleVOWithExtensionsMapsToPublicModule() {
        ModuleVO source = ModuleVO.builder()
                .id("10")
                .code("newEnergyShanxi")
                .name("新能源-山西")
                .styleSetIds(List.of(1L))
                .extensions(List.of("date-switch", "future-cap"))
                .extensionConfigs(Map.of("date-switch", Map.of("segments", List.of())))
                .build();

        PublicModuleVO publicVO = converter.toPublicVO(source);

        assertThat(publicVO.getExtensions()).containsExactly("date-switch", "future-cap");
        assertThat(publicVO.getExtensionConfigs()).containsKey("date-switch");
        assertThat(publicVO.getStyleSetIds()).containsExactly(1L);
    }

    @Test
    void entityExtensionsMapToModuleVO() {
        PgModule entity = new PgModule();
        entity.setId(10L);
        entity.setCode("newEnergyShanxi");
        entity.setName("新能源-山西");
        entity.setExtensions(List.of("date-switch"));
        entity.setExtensionConfigs(Map.of("date-switch", Map.of("segments", List.of())));

        ModuleVO vo = converter.toVO(entity);

        assertThat(vo.getExtensions()).containsExactly("date-switch");
        assertThat(vo.getExtensionConfigs()).containsKey("date-switch");
    }
}
