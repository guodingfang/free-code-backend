package com.free.page.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.exception.BusinessException;
import com.free.page.client.system.UserNameClient;
import com.free.page.mapper.PgComponentMapper;
import com.free.page.model.document.ComponentSchemaDoc;
import com.free.page.model.dto.ComponentCreateDTO;
import com.free.page.model.dto.ComponentImportDTO;
import com.free.page.model.dto.ComponentImportItemDTO;
import com.free.page.model.dto.ComponentListDTO;
import com.free.page.model.dto.ComponentUpdateDTO;
import com.free.page.model.entity.PgComponent;
import com.free.page.model.vo.ComponentImportResultVO;
import com.free.page.repository.ComponentContentRepository;
import com.free.page.repository.ComponentSchemaRepository;
import com.free.page.service.impl.ComponentServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.apache.ibatis.builder.MapperBuilderAssistant;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ComponentServiceImplTest {

    @Mock private PgComponentMapper mapper;
    @Mock private ComponentContentRepository contentRepository;
    @Mock private ComponentSchemaRepository schemaRepository;
    @Mock private UserNameClient userNameClient;

    private ComponentServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                PgComponent.class);
    }

    @BeforeEach
    void setUp() {
        service = new ComponentServiceImpl(mapper, contentRepository, schemaRepository, userNameClient);
        lenient().when(userNameClient.resolveNames(any())).thenReturn(Map.of());
    }

    @Test
    void systemListOrdersBySortThenId() {
        Page<PgComponent> page = new Page<>(1, 10);
        page.setRecords(List.of());
        page.setTotal(0);
        when(mapper.selectPage(any(Page.class), any(Wrapper.class))).thenReturn(page);

        ComponentListDTO dto = new ComponentListDTO();
        service.list(1, 10, null, "system", null, null, null, null);

        ArgumentCaptor<Wrapper<PgComponent>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(mapper).selectPage(any(Page.class), captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertThat(sql).contains("sort").contains("ASC").doesNotContain("updated_at");
    }

    @Test
    void otherTypesKeepUpdatedAtDesc() {
        Page<PgComponent> page = new Page<>(1, 10);
        page.setRecords(List.of());
        page.setTotal(0);
        when(mapper.selectPage(any(Page.class), any(Wrapper.class))).thenReturn(page);

        service.list(1, 10, null, "composite", null, null, null, null);

        ArgumentCaptor<Wrapper<PgComponent>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(mapper).selectPage(any(Page.class), captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertThat(sql).contains("updated_at").contains("DESC");
    }

    @Test
    void createNormalizesChildTypesAndAllowsTab() {
        when(mapper.selectList(any())).thenReturn(List.of(component(1L, "Button", "system"),
                component(2L, "Text", "system")));
        doAnswer(invocation -> {
            PgComponent entity = invocation.getArgument(0);
            entity.setId(10L);
            return 1;
        }).when(mapper).insert(any(PgComponent.class));
        when(schemaRepository.save(any(ComponentSchemaDoc.class))).thenAnswer(i -> i.getArgument(0));

        ComponentCreateDTO dto = new ComponentCreateDTO();
        dto.setCode("MyComp");
        dto.setName("我的组件");
        dto.setType("system");
        dto.setSchema(new HashMap<>(Map.of("config", Map.of())));
        dto.setChildTypes(List.of(" Button ", "Button", "", "Tab"));

        PgComponent created = service.create(dto, 1L, "alice");

        assertThat(created.getChildTypes()).containsExactly("Button", "Tab");
    }

    @Test
    void createRejectsNoneMixedWithOtherTypes() {
        ComponentCreateDTO dto = new ComponentCreateDTO();
        dto.setCode("Bad");
        dto.setName("Bad");
        dto.setType("system");
        dto.setSchema(new HashMap<>(Map.of("config", Map.of())));
        dto.setChildTypes(List.of("__none__", "Button"));

        assertThatThrownBy(() -> service.create(dto, 1L, "alice"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("__none__")
                .extracting("code").isEqualTo(1001);
        verify(mapper, never()).insert(any(PgComponent.class));
    }

    @Test
    void createRejectsUnknownChildType() {
        when(mapper.selectList(any())).thenReturn(List.of(component(1L, "Button", "system")));
        ComponentCreateDTO dto = new ComponentCreateDTO();
        dto.setCode("Bad");
        dto.setName("Bad");
        dto.setType("system");
        dto.setSchema(new HashMap<>(Map.of("config", Map.of())));
        dto.setChildTypes(List.of("Missing"));

        assertThatThrownBy(() -> service.create(dto, 1L, "alice"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Missing")
                .extracting("code").isEqualTo(1001);
    }

    @Test
    void updateValidatesChildTypes() {
        PgComponent existing = component(1L, "MyComp", "system");
        existing.setSchemaRef("ref1");
        when(mapper.selectById(1L)).thenReturn(existing);
        when(mapper.selectList(any())).thenReturn(List.of());

        ComponentUpdateDTO dto = new ComponentUpdateDTO();
        dto.setId(1L);
        dto.setChildTypes(List.of("Missing"));

        assertThatThrownBy(() -> service.update(1L, dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Missing");
    }

    @Test
    void importAllowsReferencesWithinSameBatch() {
        when(mapper.selectList(any())).thenReturn(List.of());
        doAnswer(invocation -> {
            PgComponent entity = invocation.getArgument(0);
            entity.setId((long) (entity.getCode().hashCode() & 0xFFFF) + 1000);
            return 1;
        }).when(mapper).insert(any(PgComponent.class));

        ComponentImportItemDTO parent = importItem("ParentComp", List.of("ChildComp", "Tab"));
        ComponentImportItemDTO child = importItem("ChildComp", List.of("__none__"));
        ComponentImportDTO dto = new ComponentImportDTO();
        dto.setItems(List.of(parent, child));

        ComponentImportResultVO result = service.importComponents(dto, 1L, "alice");

        assertThat(result.getTotal()).isEqualTo(2);
        assertThat(result.getCreated()).isEqualTo(2);
        ArgumentCaptor<PgComponent> captor = ArgumentCaptor.forClass(PgComponent.class);
        verify(mapper, org.mockito.Mockito.times(2)).insert(captor.capture());
        assertThat(captor.getAllValues().get(0).getChildTypes()).containsExactly("ChildComp", "Tab");
        assertThat(captor.getAllValues().get(1).getChildTypes()).containsExactly("__none__");
    }

    @Test
    void importRejectsUnknownChildType() {
        when(mapper.selectList(any())).thenReturn(List.of());
        ComponentImportDTO dto = new ComponentImportDTO();
        dto.setItems(List.of(importItem("A", List.of("Missing"))));

        assertThatThrownBy(() -> service.importComponents(dto, 1L, "alice"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Missing");
    }

    @Test
    void importPreservesExistingLoadingPlaceholderWhenIncomingOmitsIt() {
        PgComponent existing = component(1L, "A", "system");
        existing.setSchemaRef("ref1");
        when(mapper.selectList(any())).thenReturn(List.of(existing));
        ComponentSchemaDoc doc = new ComponentSchemaDoc();
        doc.setId("ref1");
        doc.setComponentId("1");
        Map<String, Object> oldConfig = new HashMap<>();
        oldConfig.put("loadingPlaceholder", new HashMap<>(Map.of("enabled", true, "mode", "loading")));
        Map<String, Object> oldSchema = new HashMap<>();
        oldSchema.put("config", oldConfig);
        doc.setSchema(oldSchema);
        when(schemaRepository.findByComponentId("1")).thenReturn(doc);
        when(schemaRepository.save(any(ComponentSchemaDoc.class))).thenAnswer(i -> i.getArgument(0));

        ComponentImportItemDTO item = importItem("A", null);
        item.setType("system");
        Map<String, Object> incomingSchema = new HashMap<>();
        Map<String, Object> incomingConfig = new HashMap<>();
        incomingConfig.put("props", new HashMap<>(Map.of("title", "hello")));
        incomingSchema.put("config", incomingConfig);
        item.setSchema(incomingSchema);
        ComponentImportDTO dto = new ComponentImportDTO();
        dto.setItems(List.of(item));

        service.importComponents(dto, 1L, "alice");

        verify(schemaRepository).save(any(ComponentSchemaDoc.class));
        @SuppressWarnings("unchecked")
        Map<String, Object> savedConfig = (Map<String, Object>) doc.getSchema().get("config");
        assertThat(savedConfig).containsKey("loadingPlaceholder");
        assertThat(savedConfig).containsKey("props");
        @SuppressWarnings("unchecked")
        Map<String, Object> placeholder = (Map<String, Object>) savedConfig.get("loadingPlaceholder");
        assertThat(placeholder).containsEntry("enabled", true).containsEntry("mode", "loading");
    }

    @Test
    void importUsesExplicitLoadingPlaceholderWhenProvided() {
        PgComponent existing = component(1L, "A", "system");
        existing.setSchemaRef("ref1");
        when(mapper.selectList(any())).thenReturn(List.of(existing));
        ComponentSchemaDoc doc = new ComponentSchemaDoc();
        doc.setId("ref1");
        doc.setComponentId("1");
        Map<String, Object> oldSchema = new HashMap<>();
        oldSchema.put("config", new HashMap<>(Map.of(
                "loadingPlaceholder", new HashMap<>(Map.of("enabled", true, "mode", "loading")))));
        doc.setSchema(oldSchema);
        when(schemaRepository.findByComponentId("1")).thenReturn(doc);
        when(schemaRepository.save(any(ComponentSchemaDoc.class))).thenAnswer(i -> i.getArgument(0));

        ComponentImportItemDTO item = importItem("A", null);
        item.setType("system");
        Map<String, Object> incomingSchema = new HashMap<>();
        incomingSchema.put("config", new HashMap<>(Map.of(
                "loadingPlaceholder", new HashMap<>(Map.of("enabled", false, "mode", "skeleton")))));
        item.setSchema(incomingSchema);
        ComponentImportDTO dto = new ComponentImportDTO();
        dto.setItems(List.of(item));

        service.importComponents(dto, 1L, "alice");

        @SuppressWarnings("unchecked")
        Map<String, Object> savedConfig = (Map<String, Object>) doc.getSchema().get("config");
        @SuppressWarnings("unchecked")
        Map<String, Object> placeholder = (Map<String, Object>) savedConfig.get("loadingPlaceholder");
        assertThat(placeholder).containsEntry("enabled", false).containsEntry("mode", "skeleton");
    }

    private ComponentImportItemDTO importItem(String code, List<String> childTypes) {
        ComponentImportItemDTO item = new ComponentImportItemDTO();
        item.setCode(code);
        item.setName(code);
        item.setType("composite");
        item.setChildTypes(childTypes);
        return item;
    }

    private PgComponent component(Long id, String code, String type) {
        PgComponent component = new PgComponent();
        component.setId(id);
        component.setCode(code);
        component.setType(type);
        component.setName(code);
        component.setStatus(1);
        return component;
    }
}
