package com.free.ai.client.page;

import com.free.ai.config.AiProperties;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.web.client.RestTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MaterialCatalogClientTest {

    private RestTemplate restTemplate;
    private AiProperties properties;
    private MaterialCatalogClient client;

    @BeforeEach
    void setUp() {
        restTemplate = mock(RestTemplate.class);
        properties = new AiProperties();
        client = new MaterialCatalogClient(restTemplate, new AiJson(), properties);
    }

    @Test
    void returnsEmptyWhenModuleIsMissing() {
        assertThat(client.findRelevant("做一个天气页面", null)).isEmpty();
        verify(restTemplate, never()).postForObject(anyString(), any(), eq(String.class));
    }

    @Test
    void selectsOnlyMatchingImageIconJsonWithMaterialUrl() {
        properties.getMaterials().setMaxIcons(6);
        properties.getMaterials().setMaxImages(4);
        properties.getMaterials().setMaxJson(2);
        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenReturn("""
                        {"code":0,"data":{"total":5,"list":[
                          {"name":"天气图标-阵雪","type":"icon","url":"/api/materials/asset?key=a","tags":["天气"]},
                          {"name":"天气图标-风","type":"icon","url":"/api/materials/asset?key=b","tags":["天气"]},
                          {"name":"无图","type":"internal","url":"/api/materials/asset?key=c","tags":["天气"]},
                          {"name":"外部图片","type":"image","url":"https://evil.example/x.png","tags":["天气"]},
                          {"name":"无关图标","type":"icon","url":"/api/materials/asset?key=d","tags":["首页"]}
                        ]}}
                        """);

        List<MaterialCatalogClient.MaterialItem> items =
                client.findRelevant("做一个天气页面", 123L);

        assertThat(items).extracting(MaterialCatalogClient.MaterialItem::name)
                .containsExactly("天气图标-阵雪", "天气图标-风");
    }

    @Test
    void capsIconsByConfiguredLimit() {
        properties.getMaterials().setMaxIcons(2);
        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenReturn("""
                        {"code":0,"data":{"total":4,"list":[
                          {"name":"天气图标-1","type":"icon","url":"/api/materials/asset?key=1","tags":["天气"]},
                          {"name":"天气图标-2","type":"icon","url":"/api/materials/asset?key=2","tags":["天气"]},
                          {"name":"天气图标-3","type":"icon","url":"/api/materials/asset?key=3","tags":["天气"]},
                          {"name":"天气图标-4","type":"icon","url":"/api/materials/asset?key=4","tags":["天气"]}
                        ]}}
                        """);

        List<MaterialCatalogClient.MaterialItem> items =
                client.findRelevant("天气页面", 123L);

        assertThat(items).hasSize(2);
    }

    @Test
    void returnsEmptyWhenCatalogUnavailable() {
        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenThrow(new RuntimeException("free-page down"));

        assertThat(client.findRelevant("天气页面", 123L)).isEmpty();
    }

    /** 同一模块的物料清单只拉一次：相关度按需求实时算，清单本身可以短缓存。 */
    @Test
    void cachesMaterialListPerModule() {
        properties.getMaterials().setMaxIcons(6);
        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenReturn("""
                        {"code":0,"data":{"total":1,"list":[
                          {"name":"天气图标","type":"icon","url":"/api/materials/asset?key=a","tags":["天气"]}
                        ]}}
                        """);

        assertThat(client.findRelevant("天气页面", 123L)).hasSize(1);
        assertThat(client.findRelevant("另一个天气页面", 123L)).hasSize(1);

        verify(restTemplate, times(1)).postForObject(anyString(), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void doesNotMatchGenericWordInsideLongerTag() {
        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenReturn("""
                        {"code":0,"data":{"total":1,"list":[
                          {"name":"天气图标-阵雪","type":"icon","url":"/api/materials/asset?key=a",
                           "tags":["交易日历","天气","图标"]}
                        ]}}
                        """);

        // 「交易单元」只是包含了「交易」二字，不应命中「交易日历」素材
        assertThat(client.findRelevant("做一个交易单元列表页", 123L)).isEmpty();
    }
}
