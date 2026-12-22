package com.free.page.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.free.common.exception.BusinessException;
import com.free.common.security.UserContext;
import com.free.page.mapper.PgPageEnvMapper;
import com.free.page.mapper.PgPageMapper;
import com.free.page.model.document.PageSchemaDoc;
import com.free.page.model.document.PageSchemaVersionDoc;
import com.free.page.model.entity.PgPage;
import com.free.page.model.entity.PgPageEnv;
import com.free.page.model.entity.PgStyleSet;
import com.free.page.model.vo.ModuleVO;
import com.free.page.model.vo.PublishedMenuPageVO;
import com.free.page.model.vo.PublishedMenuVO;
import com.free.page.repository.PageSchemaRepository;
import com.free.page.repository.PageSchemaVersionRepository;
import com.free.page.service.impl.PagePublicMenuServiceImpl;
import com.free.page.service.support.PageAggregationSupport;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 模块页面菜单：环境过滤（dev 工作副本 / test·pre·prod 部署指针）、microAppEnabled、
 * 路径排序与登录要求。
 */
@ExtendWith(MockitoExtension.class)
class PagePublicMenuServiceTest {

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                PgPage.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                PgPageEnv.class);
    }

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Mock private ModuleService moduleService;
    @Mock private PgPageMapper pageMapper;
    @Mock private PgPageEnvMapper pageEnvMapper;
    @Mock private PageSchemaRepository schemaRepository;
    @Mock private PageSchemaVersionRepository schemaVersionRepository;
    @Mock private PageAggregationSupport aggregationSupport;

    @InjectMocks private PagePublicMenuServiceImpl service;

    private void module() {
        ModuleVO vo = ModuleVO.builder()
                .id("10").slug("new-energy-shaanxi").name("新能源-陕西").build();
        when(moduleService.getBySlug("new-energy-shaanxi")).thenReturn(vo);
    }

    private PgPage page(long id, String name, String path, String status) {
        PgPage page = new PgPage();
        page.setId(id);
        page.setName(name);
        page.setPath(path);
        page.setStatus(status);
        return page;
    }

    private PgPageEnv pointer(long pageId, String env, String schemaRef) {
        PgPageEnv pointer = new PgPageEnv();
        pointer.setPageId(pageId);
        pointer.setEnv(env);
        pointer.setSchemaRef(schemaRef);
        return pointer;
    }

    private PageSchemaVersionDoc snapshot(String id, boolean enabled) {
        PageSchemaVersionDoc doc = new PageSchemaVersionDoc();
        doc.setId(id);
        Map<String, Object> microApp = new HashMap<>();
        microApp.put("enabled", enabled);
        Map<String, Object> config = new HashMap<>();
        config.put("microApp", microApp);
        Map<String, Object> schema = new HashMap<>();
        schema.put("config", config);
        doc.setSchema(schema);
        return doc;
    }

    @Test
    void prodAnonymousReturnsDeployedPagesAndMicroAppFromSnapshot() {
        module();
        PgPage prod = page(1L, "复盘分析", "trade-check/revenue-overview", "published");
        PgPage testOnly = page(2L, "仅测试", "a/page", "published");
        PgPage legacy = page(3L, "旧库已发布", null, "published");
        PgPage draft = page(4L, "草稿无指针", "d/page", "draft");
        when(pageMapper.selectList(any())).thenReturn(List.of(testOnly, legacy, draft, prod));
        when(pageEnvMapper.selectList(any())).thenReturn(List.of(
                pointer(1L, "prod", "s1"), pointer(2L, "test", "s2")));
        when(schemaVersionRepository.findAllById(any())).thenReturn(List.of(snapshot("s1", true)));

        PublishedMenuVO menu = service.menu("new-energy-shaanxi", null);

        assertThat(menu.getModule().getId()).isEqualTo("10");
        assertThat(menu.getModule().getSlug()).isEqualTo("new-energy-shaanxi");
        assertThat(menu.getModule().getName()).isEqualTo("新能源-陕西");
        List<PublishedMenuPageVO> pages = menu.getPages();
        // path 升序、无路径最后：prod(非空 path) → legacy(null)；testOnly 无 prod 指针、draft 未发布
        assertThat(pages).extracting(PublishedMenuPageVO::getId).containsExactly("1", "3");
        assertThat(pages.get(0).getPath()).isEqualTo("trade-check/revenue-overview");
        assertThat(pages.get(0).getMicroAppEnabled()).isTrue();
        // 旧库回落（无指针）没有快照配置可读 → null
        assertThat(pages.get(1).getPath()).isNull();
        assertThat(pages.get(1).getMicroAppEnabled()).isNull();
        assertThat(pages.get(0).getSort()).isNull();
    }

    @Test
    void previewEnvRequiresLogin() {
        assertThatThrownBy(() -> service.menu("new-energy-shaanxi", "dev"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1002);
        assertThatThrownBy(() -> service.menu("new-energy-shaanxi", "test"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1002);
        assertThatThrownBy(() -> service.menu("new-energy-shaanxi", "pre"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1002);
    }

    @Test
    void devListsAllPagesAndReadsMicroAppFromWorkingCopy() {
        UserContext.set(9L, "tester");
        module();
        PgPage draft = page(1L, "草稿", null, "draft");
        PgPage published = page(2L, "已发布", "a/page", "published");
        when(pageMapper.selectList(any())).thenReturn(List.of(draft, published));

        PageSchemaDoc draftSchema = new PageSchemaDoc();
        draftSchema.setPageId("1");
        Map<String, Object> micro = new HashMap<>();
        micro.put("enabled", false);
        Map<String, Object> config = new HashMap<>();
        config.put("microApp", micro);
        draftSchema.setConfig(config);
        PageSchemaDoc publishedSchema = new PageSchemaDoc();
        publishedSchema.setPageId("2");
        publishedSchema.setConfig(new HashMap<>());
        when(schemaRepository.findByPageIdIn(any())).thenReturn(List.of(draftSchema, publishedSchema));

        PublishedMenuVO menu = service.menu("new-energy-shaanxi", "dev");

        assertThat(menu.getPages()).extracting(PublishedMenuPageVO::getId).containsExactly("2", "1");
        assertThat(menu.getPages().get(0).getMicroAppEnabled()).isNull();
        assertThat(menu.getPages().get(1).getMicroAppEnabled()).isFalse();
    }

    @Test
    void testEnvReturnsOnlyTestPointers() {
        UserContext.set(9L, "tester");
        module();
        PgPage prod = page(1L, "生产", "b", "published");
        PgPage test = page(2L, "测试", "a", "published");
        PgPage draft = page(3L, "无指针", "c", "draft");
        when(pageMapper.selectList(any())).thenReturn(List.of(prod, test, draft));
        when(pageEnvMapper.selectList(any())).thenReturn(List.of(
                pointer(1L, "prod", "s1"), pointer(2L, "test", "s2")));
        when(schemaVersionRepository.findAllById(any())).thenReturn(List.of(snapshot("s2", true)));

        PublishedMenuVO menu = service.menu("new-energy-shaanxi", "test");

        assertThat(menu.getPages()).extracting(PublishedMenuPageVO::getId).containsExactly("2");
        assertThat(menu.getPages().get(0).getMicroAppEnabled()).isTrue();
    }

    @Test
    void moduleMissingIs1404() {
        when(moduleService.getBySlug("nope"))
                .thenThrow(new BusinessException(com.free.common.constant.ResultCode.MODULE_SLUG_NOT_FOUND,
                        "模块不存在"));

        assertThatThrownBy(() -> service.menu("nope", "prod"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1404);
    }

    @Test
    void missingModuleSlugIs1001() {
        assertThatThrownBy(() -> service.menu(" ", "prod"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1001);
    }

    @Test
    void menuIncludesModuleStyleSetsWithTokensAndOrderedIds() {
        ModuleVO vo = ModuleVO.builder()
                .id("10").slug("new-energy-shaanxi").name("新能源-陕西")
                .styleSetIds(List.of(2L, 1L))
                .build();
        when(moduleService.getBySlug("new-energy-shaanxi")).thenReturn(vo);
        when(pageMapper.selectList(any())).thenReturn(List.of());

        PgStyleSet first = new PgStyleSet();
        first.setId(2L);
        first.setCode("shanxi_classic_blue");
        first.setName("陕西经典蓝");
        first.setStatus(1);
        Map<String, Object> tokens = new HashMap<>();
        tokens.put("--primary-color", "#3185DC");
        tokens.put("__mode", "light");
        first.setTokens(tokens);
        when(aggregationSupport.loadStyleSets(vo)).thenReturn(List.of(first));

        PublishedMenuVO menu = service.menu("new-energy-shaanxi", "prod");

        assertThat(menu.getModule().getStyleSetIds()).containsExactly("2", "1");
        assertThat(menu.getStyleSets()).hasSize(1);
        assertThat(menu.getStyleSets().get(0).getId()).isEqualTo(2L);
        assertThat(menu.getStyleSets().get(0).getTokens())
                .containsEntry("--primary-color", "#3185DC")
                .containsEntry("__mode", "light");
    }
}
