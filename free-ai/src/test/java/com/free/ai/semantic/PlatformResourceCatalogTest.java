package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.client.knowledge.MetricsClient;
import com.free.ai.client.page.MaterialCatalogClient;
import com.free.ai.client.page.SemanticPageClient;
import com.free.ai.config.AiProperties;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.web.client.RestTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlatformResourceCatalogTest {

    @Test
    void injectsMaterialsIntoPlatformResources() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        SemanticPageClient pageClient = mock(SemanticPageClient.class);
        MetricsClient metricsClient = mock(MetricsClient.class);
        MaterialCatalogClient materialClient = mock(MaterialCatalogClient.class);
        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenReturn("{\"code\":0,\"data\":{\"list\":[]}}");
        when(metricsClient.resolve(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(MetricsClient.ResolveResult.unavailable("none"));
        when(materialClient.findRelevant(anyString(), anyLong())).thenReturn(List.of(
                new MaterialCatalogClient.MaterialItem(
                        "天气图标-阵雪", "icon", "/api/materials/asset?key=a",
                        List.of("天气"), 16, 16)));

        PlatformResourceCatalog catalog = new PlatformResourceCatalog(
                restTemplate, new AiJson(), new AiProperties(), pageClient, metricsClient, materialClient);

        PlatformResourceCatalog.CatalogResult result = catalog.build("做一个天气页面", 123L);

        JsonNode materials = result.payload().path("materials");
        assertThat(materials.isArray()).isTrue();
        assertThat(materials.get(0).path("name").asText()).isEqualTo("天气图标-阵雪");
        assertThat(materials.get(0).path("url").asText()).isEqualTo("/api/materials/asset?key=a");
        assertThat(result.payload().path("note").asText()).contains("materials");
    }

    /**
     * 全局资源清单（数据源/字典/变量）不随需求变化：第二次生成不应再打 3 次 HTTP。
     */
    @Test
    void cachesGlobalResourceListsBetweenBuilds() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        SemanticPageClient pageClient = mock(SemanticPageClient.class);
        MetricsClient metricsClient = mock(MetricsClient.class);
        MaterialCatalogClient materialClient = mock(MaterialCatalogClient.class);
        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenReturn("{\"code\":0,\"data\":{\"list\":["
                        + "{\"code\":\"c1\",\"name\":\"n1\",\"dictType\":\"d1\",\"dictTypeName\":\"字典1\"}]}}");
        when(metricsClient.resolve(any(), anyString(), anyLong(), anyInt()))
                .thenReturn(MetricsClient.ResolveResult.unavailable("none"));
        when(materialClient.findRelevant(anyString(), anyLong())).thenReturn(List.of());
        PlatformResourceCatalog catalog = new PlatformResourceCatalog(
                restTemplate, new AiJson(), new AiProperties(), pageClient, metricsClient, materialClient);

        catalog.build("做一个页面", 123L);
        catalog.build("做另一个页面", 123L);

        // 第一次 3 个清单各 1 次，第二次命中缓存
        verify(restTemplate, times(3)).postForObject(anyString(), any(HttpEntity.class), eq(String.class));
    }
}
