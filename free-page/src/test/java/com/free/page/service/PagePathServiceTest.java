package com.free.page.service;

import com.free.page.client.knowledge.KnowledgeIndexClient;
import com.free.page.client.quality.QualitySampleClient;
import com.free.page.client.system.AuditClient;
import com.free.page.client.system.UserNameClient;
import com.free.page.client.system.UserRoleClient;
import com.free.page.convert.PageConverter;
import com.free.page.mapper.PgModuleMapper;
import com.free.page.mapper.PgPageEnvMapper;
import com.free.page.mapper.PgPageMapper;
import com.free.page.mapper.PgPageVersionMapper;
import com.free.page.mapper.PgTemplateMapper;
import com.free.page.model.document.PageSchemaDoc;
import com.free.page.model.entity.PgPage;
import com.free.page.repository.PageSchemaRepository;
import com.free.page.repository.PageSchemaVersionRepository;
import com.free.page.repository.TemplateSchemaRepository;
import com.free.page.service.impl.PageServiceImpl;
import com.free.page.model.vo.PageMetaVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 访问路径的服务端规则：1406（未归属模块）、1407（模块内重复）、清空、
 * 改归属重校验、按路径反查。
 */
@ExtendWith(MockitoExtension.class)
class PagePathServiceTest {

    @Mock private PgPageMapper pageMapper;
    @Mock private PgPageVersionMapper pageVersionMapper;
    @Mock private PgPageEnvMapper pageEnvMapper;
    @Mock private PgModuleMapper moduleMapper;
    @Mock private PgTemplateMapper templateMapper;
    @Mock private PageSchemaRepository schemaRepository;
    @Mock private PageSchemaVersionRepository schemaVersionRepository;
    @Mock private TemplateSchemaRepository templateSchemaRepository;
    @Mock private MongoTemplate mongoTemplate;
    @Mock private UserNameClient userNameClient;
    @Mock private KnowledgeIndexClient knowledgeIndexClient;
    @Mock private QualitySampleClient qualitySampleClient;
    @Mock private PageConverter pageConverter;
    @Mock private PageAclService pageAclService;
    @Mock private UserRoleClient userRoleClient;
    @Mock private AuditClient auditClient;
    @Mock private PageVersionQueryService pageVersionQueryService;

    @InjectMocks private PageServiceImpl pageService;

    @BeforeEach
    void setUp() {
        lenient().when(pageConverter.toMetaVO(any())).thenAnswer(invocation -> {
            PgPage page = invocation.getArgument(0);
            return PageMetaVO.builder()
                    .id(String.valueOf(page.getId()))
                    .name(page.getName())
                    .moduleId(page.getModuleId() != null ? String.valueOf(page.getModuleId()) : null)
                    .path(page.getPath())
                    .build();
        });
    }

    private static PgPage page(Long id, Long moduleId, String path, String pathNorm, String name) {
        PgPage page = new PgPage();
        page.setId(id);
        page.setName(name);
        page.setModuleId(moduleId);
        page.setPath(path);
        page.setPathNorm(pathNorm);
        page.setDeleted(0);
        return page;
    }

    @Test
    void setPathRejectsPageWithoutModule() {
        when(pageMapper.selectById(1L)).thenReturn(page(1L, null, null, null, "首页"));

        assertThatThrownBy(() -> pageService.setPath(1L, "private-data-management/home"))
                .isInstanceOf(com.free.common.exception.BusinessException.class)
                .hasMessageContaining("归属模块");

        verify(pageMapper, never()).updatePath(any(), any(), any());
    }

    @Test
    void setPathRejectsDuplicateWithinSameModule() {
        when(pageMapper.selectById(1L)).thenReturn(page(1L, 10L, null, null, "新建页"));
        PgPage occupant = page(2L, 10L, "Home", "home", "首页");
        when(pageMapper.selectList(any())).thenReturn(List.of(occupant));

        assertThatThrownBy(() -> pageService.setPath(1L, "home"))
                .isInstanceOf(com.free.common.exception.BusinessException.class)
                .hasMessageContaining("首页");

        verify(pageMapper, never()).updatePath(any(), any(), any());
    }

    @Test
    void setPathKeepsOriginalButStoresNormalized() {
        when(pageMapper.selectById(1L)).thenReturn(page(1L, 10L, null, null, "机制电量"));
        when(pageMapper.selectList(any())).thenReturn(List.of());

        pageService.setPath(1L, "  Private-Data-Management//Unit-Electricity/  ");

        verify(pageMapper).updatePath(1L,
                "Private-Data-Management/Unit-Electricity",
                "private-data-management/unit-electricity");
    }

    @Test
    void setPathAllowsSamePathInAnotherModule() {
        when(pageMapper.selectById(1L)).thenReturn(page(1L, 11L, null, null, "另一个模块的首页"));
        when(pageMapper.selectList(any())).thenReturn(List.of(page(2L, 10L, "home", "home", "首页")));

        pageService.setPath(1L, "home");

        verify(pageMapper).updatePath(1L, "home", "home");
    }

    @Test
    void blankPathClearsBothColumns() {
        when(pageMapper.selectById(1L)).thenReturn(page(1L, 10L, "home", "home", "首页"));

        pageService.setPath(1L, "   ");

        verify(pageMapper).updatePath(1L, null, null);
    }

    @Test
    void unbindingModuleClearsPath() {        PgPage bound = page(1L, 10L, "Private-Data/Home", "private-data/home", "首页");
        when(pageMapper.selectById(1L)).thenReturn(bound);

        PageMetaVO vo = pageService.setModule(1L, null);

        verify(pageMapper).updatePath(1L, null, null);
        assertThat(vo.getPath()).isNull();
    }

    @Test
    void movingToModuleWithSamePathIsRejectedAndKeepsPath() {
        PgPage moving = page(1L, 10L, "Home", "home", "首页");
        when(pageMapper.selectById(1L)).thenReturn(moving);
        when(pageMapper.selectList(any())).thenReturn(List.of(page(2L, 11L, "Home", "home", "目标模块首页")));

        assertThatThrownBy(() -> pageService.setModule(1L, 11L))
                .isInstanceOf(com.free.common.exception.BusinessException.class)
                .hasMessageContaining("目标模块首页");

        // 冲突时绝不清空路径
        verify(pageMapper, never()).updatePath(any(), any(), any());
        assertThat(moving.getPath()).isEqualTo("Home");
    }

    @Test
    void movingToFreeModuleSucceeds() {
        PgPage moving = page(1L, 10L, "Home", "home", "首页");
        when(pageMapper.selectById(1L)).thenReturn(moving);
        when(pageMapper.selectList(any())).thenReturn(List.of());

        pageService.setModule(1L, 11L);

        assertThat(moving.getModuleId()).isEqualTo(11L);
        assertThat(moving.getPath()).isEqualTo("Home");
    }

    @Test
    void findPageIdByPathReturnsMatchingPageInModule() {
        when(pageMapper.selectList(any())).thenReturn(List.of(
                page(2L, 10L, "Home", "home", "别的模块"),
                page(3L, 11L, "Home", "home", "目标页")));

        assertThat(pageService.findPageIdByPath(11L, "home")).isEqualTo(3L);
    }

    @Test
    void findPageIdByPathThrows1405WhenMissing() {
        when(pageMapper.selectList(any())).thenReturn(List.of());

        assertThatThrownBy(() -> pageService.findPageIdByPath(11L, "home"))
                .isInstanceOf(com.free.common.exception.BusinessException.class)
                .hasMessageContaining("没有对应页面");
    }

    @Test
    void saveSchemaAppliesPathFromConfigProps() {
        PgPage page = page(1L, 10L, null, null, "机制电量");
        when(pageMapper.selectById(1L)).thenReturn(page);
        when(pageMapper.selectList(any())).thenReturn(List.of());

        PageSchemaDoc doc = new PageSchemaDoc();
        doc.setPageId("1");
        when(schemaRepository.findByPageId("1")).thenReturn(doc);

        Map<String, Object> props = new LinkedHashMap<>();
        props.put("path", "Private-Data-Management/Unit-Electricity");
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("props", props);
        pageService.saveSchema(1L, Map.of("config", config));

        verify(pageMapper).updatePath(1L,
                "Private-Data-Management/Unit-Electricity",
                "private-data-management/unit-electricity");
    }

    @Test
    void saveSchemaWithoutPathKeyKeepsExistingPath() {
        PgPage page = page(1L, 10L, "Home", "home", "首页");
        when(pageMapper.selectById(1L)).thenReturn(page);

        PageSchemaDoc doc = new PageSchemaDoc();
        doc.setPageId("1");
        when(schemaRepository.findByPageId("1")).thenReturn(doc);

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("props", new LinkedHashMap<>(Map.of("env", "dev")));
        pageService.saveSchema(1L, Map.of("config", config));

        verify(pageMapper, never()).updatePath(any(), any(), any());
        assertThat(page.getPath()).isEqualTo("Home");
    }

    @Test
    void saveSchemaClearsPathWhenExplicitlyNull() {
        PgPage page = page(1L, 10L, "Home", "home", "首页");
        when(pageMapper.selectById(1L)).thenReturn(page);

        PageSchemaDoc doc = new PageSchemaDoc();
        doc.setPageId("1");
        when(schemaRepository.findByPageId("1")).thenReturn(doc);

        Map<String, Object> props = new LinkedHashMap<>();
        props.put("path", null);
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("props", props);
        pageService.saveSchema(1L, Map.of("config", config));

        verify(pageMapper).updatePath(eq(1L), isNull(), isNull());
    }
}
