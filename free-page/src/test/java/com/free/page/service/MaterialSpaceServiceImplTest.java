package com.free.page.service;

import com.free.common.exception.BusinessException;
import com.free.page.convert.MaterialSpaceConverter;
import com.free.page.mapper.PgMaterialMapper;
import com.free.page.mapper.PgMaterialSpaceMapper;
import com.free.page.model.dto.MaterialSpaceCreateDTO;
import com.free.page.model.dto.MaterialSpaceListDTO;
import com.free.page.model.dto.MaterialSpaceUpdateDTO;
import com.free.page.model.entity.PgMaterialSpace;
import com.free.page.model.vo.MaterialSpaceVO;
import com.free.page.service.impl.MaterialSpaceServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.Mock;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;

@ExtendWith(MockitoExtension.class)
class MaterialSpaceServiceImplTest {

    /** LambdaQueryWrapper 解析列名需要 MyBatis-Plus 的 TableInfo 缓存（单测无 Mapper 上下文）。 */
    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), PgMaterialSpace.class);
    }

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

    @Test
    @SuppressWarnings("unchecked")
    void listFiltersByModuleId() {
        PgMaterialSpace defaultSpace = space(1L, "默认空间");
        defaultSpace.setIsDefault(1);
        when(mapper.selectOne(any())).thenReturn(defaultSpace);
        when(mapper.selectList(any())).thenReturn(List.of(space(5L, "新能源")));
        when(materialMapper.countBySpace()).thenReturn(List.of());

        MaterialSpaceListDTO dto = new MaterialSpaceListDTO();
        dto.setModuleId(2112373170365976578L);

        service.list(dto);

        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<
                PgMaterialSpace>> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class);
        verify(mapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("module_id");
        assertThat(captor.getValue().getParamNameValuePairs().values())
                .contains(2112373170365976578L);
    }

    @Test
    void idsForModuleNoLongerIncludesDefaultSpace() {
        when(mapper.selectList(any())).thenReturn(List.of(space(5L, "新能源")));

        List<Long> ids = service.idsForModule(10L);

        assertThat(ids).containsExactly(5L);
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<
                PgMaterialSpace>> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class);
        verify(mapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment())
                .contains("module_id")
                .doesNotContain("is_default");
    }

    @Test
    @SuppressWarnings("unchecked")
    void setSpaceIdsForModuleRebindsAndUnbinds() {
        PgMaterialSpace unbound = space(5L, "未绑定");
        PgMaterialSpace other = space(6L, "绑定别的模块");
        other.setModuleId(99L);
        PgMaterialSpace current = space(7L, "原本属于本模块");
        current.setModuleId(10L);
        when(mapper.selectBatchIds(List.of(5L, 6L))).thenReturn(List.of(unbound, other));
        when(mapper.selectList(any())).thenReturn(List.of(current));

        List<String> ids = service.setSpaceIdsForModule(10L, List.of(5L, 6L));

        assertThat(ids).containsExactly("5", "6");
        // current 解除绑定 + 两个目标（一个绑定、一个改绑）→ 共 3 次更新
        verify(mapper, times(3)).update(isNull(), any());
    }

    @Test
    void setSpaceIdsForModuleRejectsDefaultSpace() {
        PgMaterialSpace def = space(1L, "默认空间");
        def.setIsDefault(1);
        when(mapper.selectBatchIds(List.of(1L))).thenReturn(List.of(def));

        assertThatThrownBy(() -> service.setSpaceIdsForModule(10L, List.of(1L)))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1200);
    }

    @Test
    void setSpaceIdsForModuleRejectsUnknownSpace() {
        when(mapper.selectBatchIds(List.of(404L))).thenReturn(List.of());

        assertThatThrownBy(() -> service.setSpaceIdsForModule(10L, List.of(404L)))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1001);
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
