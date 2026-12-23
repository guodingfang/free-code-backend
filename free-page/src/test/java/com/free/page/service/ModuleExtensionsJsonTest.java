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
}
