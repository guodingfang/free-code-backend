package com.free.page.service;

import com.free.common.exception.BusinessException;
import com.free.page.convert.MaterialSpaceConverter;
import com.free.page.mapper.PgMaterialMapper;
import com.free.page.mapper.PgMaterialSpaceMapper;
import com.free.page.model.dto.MaterialSpaceCreateDTO;
import com.free.page.model.dto.MaterialSpaceUpdateDTO;
import com.free.page.model.entity.PgMaterialSpace;
import com.free.page.model.vo.MaterialSpaceVO;
import com.free.page.service.impl.MaterialSpaceServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MaterialSpaceServiceImplTest {

    @Mock
    private PgMaterialSpaceMapper mapper;

    @Mock
    private PgMaterialMapper materialMapper;

    private MaterialSpaceServiceImpl service;
    private final MaterialSpaceConverter converter = Mappers.getMapper(MaterialSpaceConverter.class);

    @BeforeEach
    void setUp() {
        service = new MaterialSpaceServiceImpl(mapper, materialMapper, converter);
    }

    @Test
    void createGeneratesCodeWhenAbsent() {
        when(mapper.selectCount(any())).thenReturn(0L);
        doAnswer(invocation -> {
            PgMaterialSpace space = invocation.getArgument(0);
            space.setId(5L);
            return 1;
        }).when(mapper).insert(any(PgMaterialSpace.class));

        MaterialSpaceCreateDTO dto = new MaterialSpaceCreateDTO();
        dto.setName(" 新能源项目 ");
        MaterialSpaceVO vo = service.create(dto, 7L, "alice");

        assertThat(vo.getId()).isEqualTo("5");
        assertThat(vo.getName()).isEqualTo("新能源项目");
        assertThat(vo.getCode()).startsWith("space_");
        assertThat(vo.getOwnerId()).isEqualTo("7");
        assertThat(vo.isDefaultSpace()).isFalse();
        assertThat(vo.getMaterialCount()).isZero();
    }

    @Test
    void createRejectsDuplicateCode() {
        when(mapper.selectCount(any())).thenReturn(1L);
        MaterialSpaceCreateDTO dto = new MaterialSpaceCreateDTO();
        dto.setName("重复");
        dto.setCode("dup");
        assertThatThrownBy(() -> service.create(dto, 1L, "alice"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1101);
    }

    @Test
    void updateOnlyOwnerOrAdmin() {
        PgMaterialSpace space = space(5L, "新能源");
        when(mapper.selectById(5L)).thenReturn(space);
        MaterialSpaceUpdateDTO dto = new MaterialSpaceUpdateDTO();
        dto.setId(5L);
        dto.setName("改名");

        assertThatThrownBy(() -> service.update(dto, 2L, "bob"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1004);

        when(materialMapper.selectCount(any())).thenReturn(2L);
        MaterialSpaceVO vo = service.update(dto, 7L, "alice");
        assertThat(vo.getName()).isEqualTo("改名");
        assertThat(vo.getMaterialCount()).isEqualTo(2);
        verify(mapper).updateById(space);
    }

    @Test
    void deleteChecksDefaultOwnershipAndNonEmpty() {
        PgMaterialSpace defaultSpace = space(1L, "默认空间");
        defaultSpace.setIsDefault(1);
        when(mapper.selectById(1L)).thenReturn(defaultSpace);
        assertThatThrownBy(() -> service.delete(1L, 7L, "alice"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("默认空间");

        PgMaterialSpace space = space(5L, "新能源");
        when(mapper.selectById(5L)).thenReturn(space);
        assertThatThrownBy(() -> service.delete(5L, 2L, "bob"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1004);

        when(materialMapper.selectCount(any())).thenReturn(3L);
        assertThatThrownBy(() -> service.delete(5L, 7L, "alice"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1102);

        when(materialMapper.selectCount(any())).thenReturn(0L);
        service.delete(5L, 99L, "admin");
        verify(mapper).deleteById(5L);
    }

    @Test
    void ensureDefaultSpaceCreatesAndBackfillsOnlyOnce() {
        PgMaterialSpace existing = space(1L, "默认空间");
        existing.setCode("default");
        existing.setIsDefault(1);
        when(mapper.selectOne(any())).thenReturn(null, null, existing);
        doAnswer(invocation -> {
            PgMaterialSpace created = invocation.getArgument(0);
            created.setId(1L);
            return 1;
        }).when(mapper).insert(any(PgMaterialSpace.class));
        when(materialMapper.backfillSpaceId(1L)).thenReturn(2);

        PgMaterialSpace first = service.ensureDefaultSpace();
        PgMaterialSpace second = service.ensureDefaultSpace();

        assertThat(first.getId()).isEqualTo(1L);
        assertThat(first.getCode()).isEqualTo("default");
        assertThat(second.getId()).isEqualTo(1L);
        verify(materialMapper).backfillSpaceId(1L);
    }

    @Test
    void listReturnsCountsBySpace() {
        PgMaterialSpace defaultSpace = space(1L, "默认空间");
        defaultSpace.setIsDefault(1);
        when(mapper.selectOne(any())).thenReturn(defaultSpace);
        when(mapper.selectList(any())).thenReturn(List.of(defaultSpace, space(5L, "新能源")));
        PgMaterialMapper.SpaceCount count = new PgMaterialMapper.SpaceCount();
        count.setSpaceId(5L);
        count.setMaterialCount(4L);
        when(materialMapper.countBySpace()).thenReturn(List.of(count));

        List<MaterialSpaceVO> list = service.list(null);

        assertThat(list).hasSize(2);
        assertThat(list.get(0).isDefaultSpace()).isTrue();
        assertThat(list.get(0).getMaterialCount()).isZero();
        assertThat(list.get(1).getMaterialCount()).isEqualTo(4);
        verify(materialMapper).backfillSpaceId(1L);
    }

    private PgMaterialSpace space(Long id, String name) {
        PgMaterialSpace space = new PgMaterialSpace();
        space.setId(id);
        space.setCode("space_" + id);
        space.setName(name);
        space.setOwnerId(7L);
        space.setOwnerName("alice");
        space.setIsDefault(0);
        space.setSort(0);
        space.setDeleted(0);
        return space;
    }
}
