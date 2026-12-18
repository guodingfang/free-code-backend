package com.free.page.service;

import com.free.page.convert.DataSourceConverter;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.page.convert.DictConverter;
import com.free.page.convert.ModuleConverter;
import com.free.page.convert.VariableConverter;
import com.free.page.mapper.PgDataSourceMapper;
import com.free.page.mapper.PgDictMapper;
import com.free.page.mapper.PgModuleDataSourceMapper;
import com.free.page.mapper.PgModuleDictMapper;
import com.free.page.mapper.PgModuleVariableMapper;
import com.free.page.mapper.PgVariableMapper;
import com.free.page.model.entity.PgDataSource;
import com.free.page.model.entity.PgModuleDataSource;
import com.free.page.model.vo.ModuleVO;
import com.free.page.model.vo.PublicDataSourceVO;
import com.free.page.model.vo.PublicModuleVO;
import com.free.page.model.vo.PublishedPageVO;
import com.free.page.service.impl.PagePublicServiceImpl;
import com.free.page.service.support.PageAggregationSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 公开聚合接口的脱敏开关：{@code env=dev} 关闭脱敏（字面量 token 原样下发），
 * 其它环境仍然按敏感键删除。
 */
@ExtendWith(MockitoExtension.class)
class PagePublicServiceSanitizeTest {

    private static final String LITERAL_TOKEN = "eyJhbGciOiJIUzI1NiJ9.dev-literal-credential";
    private static final String TEMPLATE_TOKEN = "{{ localStorage.getItem('token') }}";

    @Mock private PageService pageService;
    @Mock private ModuleService moduleService;
    @Mock private PageAggregationSupport aggregationSupport;
    @Mock private PgModuleDictMapper moduleDictMapper;
    @Mock private PgModuleVariableMapper moduleVariableMapper;
    @Mock private PgModuleDataSourceMapper moduleDataSourceMapper;
    @Mock private PgDictMapper dictMapper;
    @Mock private PgVariableMapper variableMapper;
    @Mock private PgDataSourceMapper dataSourceMapper;
    @Mock private DictConverter dictConverter;
    @Mock private VariableConverter variableConverter;
    @Mock private DataSourceConverter dataSourceConverter;
    @Mock private ModuleConverter moduleConverter;

    private PagePublicService service;

    @BeforeEach
    void setUp() {
        service = new PagePublicServiceImpl(pageService, moduleService, aggregationSupport,
                moduleDictMapper, moduleVariableMapper, moduleDataSourceMapper,
                dictMapper, variableMapper, dataSourceMapper,
                dictConverter, variableConverter, dataSourceConverter, moduleConverter);

        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("token", LITERAL_TOKEN);
        headers.put("apiId", TEMPLATE_TOKEN);

        PgDataSource dataSource = new PgDataSource();
        dataSource.setId(100L);
        dataSource.setCode("list");
        dataSource.setName("列表");
        dataSource.setStatus(1);
        dataSource.setHeaders(headers);

        PgModuleDataSource link = new PgModuleDataSource();
        link.setModuleId(10L);
        link.setDataSourceId(100L);

        Map<String, Object> devEnv = new LinkedHashMap<>();
        devEnv.put("baseUrl", "http://127.0.0.1:21001/api");
        devEnv.put("headers", headers);
        Map<String, Object> envs = new LinkedHashMap<>();
        envs.put("dev", new LinkedHashMap<>(devEnv));

        ModuleVO module = ModuleVO.builder().id("10").code("newEnergyShanxi").name("新能源")
                .status(1).envs(envs).build();

        lenient().when(pageService.getPublishedSchema(eq(1L), anyString()))
                .thenReturn(Map.of("moduleId", "10"));
        lenient().when(aggregationSupport.loadModule(any())).thenReturn(module);
        lenient().when(aggregationSupport.loadStyleSetsForPage(any(), anyList())).thenReturn(List.of());
        lenient().when(moduleDictMapper.selectList(any())).thenReturn(List.of());
        lenient().when(moduleVariableMapper.selectList(any())).thenReturn(List.of());
        lenient().when(moduleDataSourceMapper.selectList(any())).thenReturn(List.of(link));
        lenient().when(dataSourceMapper.selectBatchIds(anyList())).thenReturn(List.of(dataSource));
        lenient().when(dataSourceConverter.toPublicVO(any())).thenAnswer(invocation -> {
            PgDataSource source = invocation.getArgument(0);
            return PublicDataSourceVO.builder()
                    .id(String.valueOf(source.getId()))
                    .code(source.getCode())
                    .status(source.getStatus())
                    .build();
        });
        lenient().when(moduleConverter.toPublicVO(any())).thenAnswer(invocation -> {
            ModuleVO source = invocation.getArgument(0);
            return PublicModuleVO.builder().id(source.getId()).code(source.getCode()).build();
        });
    }

    @Test
    void devKeepsLiteralTokenInHeaders() {
        PublishedPageVO vo = service.published(1L, "dev");

        assertThat(vo.getDataSources()).hasSize(1);
        assertThat(vo.getDataSources().get(0).getHeaders())
                .containsEntry("token", LITERAL_TOKEN)
                .containsEntry("apiId", TEMPLATE_TOKEN);
    }

    @Test
    void devKeepsLiteralTokenInModuleEnvs() {
        PublishedPageVO vo = service.published(1L, "dev");

        assertThat(vo.getModule()).isNotNull();
        assertThat(vo.getModule().getEnvs()).containsKey("headers");
        @SuppressWarnings("unchecked")
        Map<String, Object> headers = (Map<String, Object>) vo.getModule().getEnvs().get("headers");
        assertThat(headers).containsEntry("token", LITERAL_TOKEN);
    }

    @Test
    void prodStillRemovesLiteralToken() {
        when(pageService.getPublishedSchema(eq(1L), eq("prod")))
                .thenReturn(Map.of("moduleId", "10"));

        PublishedPageVO vo = service.published(1L, "prod");

        assertThat(vo.getDataSources()).hasSize(1);
        assertThat(vo.getDataSources().get(0).getHeaders())
                .containsEntry("apiId", TEMPLATE_TOKEN)
                .doesNotContainKey("token");
    }

    @Test
    void defaultEnvIsProdAndRedacts() {
        when(pageService.getPublishedSchema(eq(1L), eq(null)))
                .thenReturn(Map.of("moduleId", "10"));

        PublishedPageVO vo = service.published(1L, null);

        assertThat(vo.getDataSources().get(0).getHeaders()).doesNotContainKey("token");
    }

    @Test
    void publishedByPathResolvesModuleThenPage() {
        when(moduleService.getBySlug("new-energy-shaanxi"))
                .thenReturn(ModuleVO.builder().id("10").code("newEnergyShaanxi").build());
        when(pageService.findPageIdByPath(10L, "private-data-management/unit-electricity"))
                .thenReturn(1L);

        PublishedPageVO vo = service.publishedByPath("new-energy-shaanxi",
                " Private-Data-Management//Unit-Electricity ", "dev");

        assertThat(vo.getDataSources()).hasSize(1);
    }

    @Test
    void publishedByPathRequiresBothParams() {
        assertThatThrownBy(() -> service.publishedByPath("new-energy-shaanxi", "  ", "dev"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("moduleSlug 与 path");
        assertThatThrownBy(() -> service.publishedByPath("  ", "home", "dev"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("moduleSlug 与 path");
    }

    @Test
    void publishedByPathPropagatesModuleNotFound() {
        when(moduleService.getBySlug("nope"))
                .thenThrow(new BusinessException(ResultCode.MODULE_SLUG_NOT_FOUND, "模块不存在"));

        assertThatThrownBy(() -> service.publishedByPath("nope", "home", "dev"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("模块不存在");
    }
}
