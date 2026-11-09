package com.free.knowledge.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * Qdrant 的独立 HTTP 客户端配置。
 * <p>
 * Qdrant 是内网派生索引，不在 Nacos 服务发现里；超时刻意设得很短，
 * 检索不能因为向量库抖动而阻塞。
 */
@Configuration
public class QdrantConfig {

    @Bean
    public RestTemplate qdrantRestTemplate(KnowledgeProperties properties) {
        KnowledgeProperties.Qdrant qdrant = properties.getQdrant();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(millis(qdrant.getConnectTimeout(), 500));
        factory.setReadTimeout(millis(qdrant.getReadTimeout(), 1_500));
        return new RestTemplate(factory);
    }

    private int millis(java.time.Duration value, int fallback) {
        return value == null ? fallback : (int) Math.max(value.toMillis(), 1L);
    }
}
