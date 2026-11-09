package com.free.ai.client.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.ai.config.AiProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KnowledgeComponentCatalogProviderTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void compactsComponentListForPromptContext() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenReturn("{\"code\":0,\"data\":{\"list\":["
                        + "{\"type\":\"line-chart\",\"name\":\"折线图\",\"groupName\":\"图表\","
                        + "\"source\":\"system\",\"semanticDesc\":\"趋势\",\"useWhen\":\"时间序列\","
                        + "\"childTypes\":[\"card\"]},"
                        + "{\"name\":\"没有 type 的条目\"}]}}");

        JsonNode catalog = provider(restTemplate, Duration.ofMinutes(5)).fetchCatalog();

        assertThat(catalog).isNotNull();
        assertThat(catalog).hasSize(1);
        JsonNode item = catalog.get(0);
        assertThat(item.path("type").asText()).isEqualTo("line-chart");
        assertThat(item.path("name").asText()).isEqualTo("折线图");
        assertThat(item.path("group").asText()).isEqualTo("图表");
        assertThat(item.path("useWhen").asText()).isEqualTo("时间序列");
        assertThat(item.path("childTypes").size()).isEqualTo(1);
        // 列表接口不返回契约明细，目录里也不应出现
        assertThat(item.has("propsSchema")).isFalse();
    }

    @Test
    void cachesSuccessfulCatalogWithinTtl() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenReturn("{\"code\":0,\"data\":{\"list\":[{\"type\":\"card\"}]}}");
        KnowledgeComponentCatalogProvider provider = provider(restTemplate, Duration.ofMinutes(5));

        provider.fetchCatalog();
        provider.fetchCatalog();

        verify(restTemplate, times(1)).postForObject(anyString(), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void degradesToNullAndNegativeCachesWhenKnowledgeUnavailable() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenThrow(new RestClientException("connection refused"));
        KnowledgeComponentCatalogProvider provider = provider(restTemplate, Duration.ofSeconds(30));

        assertThat(provider.fetchCatalog()).isNull();
        assertThat(provider.fetchCatalog()).isNull();
        verify(restTemplate, times(1)).postForObject(anyString(), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void returnsNullOnBusinessError() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenReturn("{\"code\":1100,\"message\":\"组件不存在\"}");

        assertThat(provider(restTemplate, Duration.ofSeconds(30)).fetchCatalog()).isNull();
    }

    private KnowledgeComponentCatalogProvider provider(RestTemplate restTemplate, Duration ttl) {
        AiProperties properties = new AiProperties();
        properties.getKnowledge().setCacheTtl(ttl);
        properties.getKnowledge().setFailureCacheTtl(ttl);
        return new KnowledgeComponentCatalogProvider(restTemplate, objectMapper, properties);
    }
}
