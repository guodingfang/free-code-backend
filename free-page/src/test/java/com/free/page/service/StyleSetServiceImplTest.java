package com.free.page.service;

import com.free.common.exception.BusinessException;
import com.free.page.mapper.PgModuleMapper;
import com.free.page.mapper.PgStyleSetMapper;
import com.free.page.model.dto.StyleSetCreateDTO;
import com.free.page.model.dto.StyleSetUpdateDTO;
import com.free.page.model.entity.PgModule;
import com.free.page.model.entity.PgStyleSet;
import com.free.page.service.impl.StyleSetServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 样式集校验：编码唯一 / 创建后不可改、长度与字符、tokens 原样存取（不裁剪新增 Token），
 * 删除时清理模块引用。
 */
@ExtendWith(MockitoExtension.class)
class StyleSetServiceImplTest {

    @Mock private PgStyleSetMapper mapper;
    @Mock private PgModuleMapper moduleMapper;

    private StyleSetServiceImpl service() {
        return new StyleSetServiceImpl(mapper, moduleMapper);
    }

    private StyleSetCreateDTO dto(String code) {
        StyleSetCreateDTO dto = new StyleSetCreateDTO();
        dto.setCode(code);
        dto.setName("测试主题");
        dto.setDescription("描述");
        dto.setStatus(1);
        return dto;
    }

    @Test
    void createKeepsAllTokenKeysIncludingNewAndMode() {
        when(mapper.selectCount(any())).thenReturn(0L);
        Map<String, Object> tokens = new LinkedHashMap<>();
        tokens.put("--table-header-bg-color", "var(--background-color-subtle)");
        tokens.put("--input-border-color", "color-mix(in srgb, #fff 20%, #000)");
        tokens.put("--card-bg-color", "#ffffff");
        tokens.put("--chart-axis-color", "rgba(0,0,0,0.5)");
        tokens.put("__mode", "dark");
        for (int i = 0; i < 150; i++) {
            tokens.put("--token-" + i, "var(--base-" + i + ")");
        }
        StyleSetCreateDTO dto = dto("test_theme");
        dto.setTokens(tokens);

        StyleSetServiceImpl service = service();
        PgStyleSet created = service.create(dto);

        assertThat(created.getCode()).isEqualTo("test_theme");
        assertThat(created.getName()).isEqualTo("测试主题");
        assertThat(created.getStatus()).isEqualTo(1);
        assertThat(created.getTokens()).containsAllEntriesOf(tokens);
        assertThat(created.getTokens()).hasSize(tokens.size());
        assertThat(created.getTokens().get("--table-header-bg-color"))
                .isEqualTo("var(--background-color-subtle)");
        assertThat(created.getTokens().get("--input-border-color"))
                .isEqualTo("color-mix(in srgb, #fff 20%, #000)");
        assertThat(created.getTokens()).containsEntry("__mode", "dark");
        verify(mapper).insert(created);
    }

    @Test
    void duplicateCodeIsBusinessError() {
        when(mapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> service().create(dto("dup")))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1101);
    }

    @Test
    void duplicateKeyFromSoftDeletedRowIsBusinessError() {
        when(mapper.selectCount(any())).thenReturn(0L);
        when(mapper.insert(any(PgStyleSet.class))).thenThrow(new DuplicateKeyException("dup"));

        assertThatThrownBy(() -> service().create(dto("old_deleted")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("样式集编码已存在");
        assertThatThrownBy(() -> service().create(dto("old_deleted")))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1101);
    }

    @Test
    void invalidCodeNameAndTokensAreRejected() {
        assertThatThrownBy(() -> service().create(dto("bad code")))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo(1001);
        assertThatThrownBy(() -> service().create(dto("a".repeat(51))))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo(1001);

        StyleSetCreateDTO longName = dto("ok");
        longName.setName("n".repeat(101));
        assertThatThrownBy(() -> service().create(longName))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo(1001);

        StyleSetCreateDTO badKey = dto("ok");
        badKey.setTokens(Map.of("primary-color", "#fff"));
        assertThatThrownBy(() -> service().create(badKey))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo(1001);

        StyleSetCreateDTO nonString = dto("ok");
        nonString.setTokens(Map.of("--primary-color", 123));
        assertThatThrownBy(() -> service().create(nonString))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo(1001);
    }

    @Test
    void updateIsPartialAndCodeIsImmutable() {
        PgStyleSet entity = new PgStyleSet();
        entity.setId(102L);
        entity.setCode("test_theme");
        entity.setName("旧名");
        entity.setDescription("旧描述");
        entity.setTokens(Map.of("--primary-color", "#ff0000"));
        when(mapper.selectById(102L)).thenReturn(entity);

        StyleSetUpdateDTO dto = new StyleSetUpdateDTO();
        dto.setId(102L);
        dto.setName("新名");
        dto.setCode("test_theme");
        dto.setTokens(Map.of("--primary-color", "#00ff00", "__mode", "dark"));

        PgStyleSet updated = service().update(dto);

        assertThat(updated.getName()).isEqualTo("新名");
        assertThat(updated.getDescription()).isEqualTo("旧描述");
        assertThat(updated.getTokens()).containsEntry("--primary-color", "#00ff00")
                .containsEntry("__mode", "dark");
        verify(mapper).updateById(entity);

        StyleSetUpdateDTO changeCode = new StyleSetUpdateDTO();
        changeCode.setId(102L);
        changeCode.setCode("another");
        assertThatThrownBy(() -> service().update(changeCode))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不可修改");
    }

    @Test
    void updateMissingIsNotFound() {
        when(mapper.selectById(9L)).thenReturn(null);
        StyleSetUpdateDTO dto = new StyleSetUpdateDTO();
        dto.setId(9L);
        assertThatThrownBy(() -> service().update(dto))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1100);
    }

    @Test
    void deleteCleansModuleReferences() {
        PgStyleSet entity = new PgStyleSet();
        entity.setId(102L);
        entity.setCode("test_theme");
        when(mapper.selectById(102L)).thenReturn(entity);

        PgModule other = new PgModule();
        other.setId(1L);
        other.setStyleSetIds(new ArrayList<>(List.of(1L, 2L)));
        PgModule referencing = new PgModule();
        referencing.setId(2L);
        referencing.setStyleSetIds(new ArrayList<>(List.of(102L, 5L)));
        PgModule empty = new PgModule();
        empty.setId(3L);
        when(moduleMapper.selectList(any())).thenReturn(List.of(other, referencing, empty));

        service().delete(102L);

        verify(mapper).deleteById(102L);
        assertThat(referencing.getStyleSetIds()).containsExactly(5L);
        assertThat(other.getStyleSetIds()).containsExactly(1L, 2L);
        verify(moduleMapper).updateById(referencing);
        verify(moduleMapper, never()).updateById(other);
    }
}
