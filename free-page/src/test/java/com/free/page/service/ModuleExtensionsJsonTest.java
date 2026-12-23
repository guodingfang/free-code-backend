package com.free.page.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.page.model.dto.ModuleCreateDTO;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@code extensions} 只接受字符串数组：数字 / 布尔 / 对象元素不能被 Jackson 悄悄强转成字符串。
 */
class ModuleExtensionsJsonTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void acceptsStringArray() throws Exception {
        ModuleCreateDTO dto = mapper.readValue(
                "{\"code\":\"m\",\"name\":\"模块\",\"extensions\":[\"date-switch\",\"future-cap\"]}",
                ModuleCreateDTO.class);

        assertThat(dto.getExtensions()).containsExactly("date-switch", "future-cap");
    }

    @Test
    void rejectsNonArrayAndNonStringElements() {
        assertThatThrownBy(() -> mapper.readValue(
                "{\"code\":\"m\",\"name\":\"模块\",\"extensions\":\"date-switch\"}",
                ModuleCreateDTO.class)).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> mapper.readValue(
                "{\"code\":\"m\",\"name\":\"模块\",\"extensions\":[123]}",
                ModuleCreateDTO.class)).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> mapper.readValue(
                "{\"code\":\"m\",\"name\":\"模块\",\"extensions\":[{\"id\":\"x\"}]}",
                ModuleCreateDTO.class)).isInstanceOf(Exception.class);
    }

    @Test
    void parsesExtensionConfigsObjectWithNestedStructures() throws Exception {
        String json = "{\"code\":\"m\",\"name\":\"模块\",\"extensionConfigs\":{"
                + "\"date-switch\":{\"segments\":[{\"id\":\"seg_2026\",\"label\":\"2026 年\","
                + "\"start\":\"2026-01-01\",\"end\":\"2026-12-31\"}]},"
                + "\"unknown-cap\":{\"anything\":[1,\"x\",true]}}}";
        ModuleCreateDTO dto = mapper.readValue(json, ModuleCreateDTO.class);

        assertThat(dto.getExtensionConfigs()).containsOnlyKeys("date-switch", "unknown-cap");
        assertThat(dto.getExtensionConfigs().get("date-switch").toString()).contains("seg_2026");
    }

    @Test
    void emptyObjectIsNotNullSoItCanClearOnUpdate() throws Exception {
        ModuleCreateDTO dto = mapper.readValue(
                "{\"code\":\"m\",\"name\":\"模块\",\"extensionConfigs\":{}}",
                ModuleCreateDTO.class);

        assertThat(dto.getExtensionConfigs()).isNotNull().isEmpty();
    }

    @Test
    void rejectsNonObjectExtensionConfigs() {
        assertThatThrownBy(() -> mapper.readValue(
                "{\"code\":\"m\",\"name\":\"模块\",\"extensionConfigs\":[]}",
                ModuleCreateDTO.class)).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> mapper.readValue(
                "{\"code\":\"m\",\"name\":\"模块\",\"extensionConfigs\":\"date-switch\"}",
                ModuleCreateDTO.class)).isInstanceOf(Exception.class);
    }

    @Test
    void nullExtensionConfigsStaysNullSoUpdateCanSkip() throws Exception {
        ModuleCreateDTO dto = mapper.readValue(
                "{\"code\":\"m\",\"name\":\"模块\",\"extensionConfigs\":null}",
                ModuleCreateDTO.class);

        assertThat(dto.getExtensionConfigs()).isNull();
    }
}
