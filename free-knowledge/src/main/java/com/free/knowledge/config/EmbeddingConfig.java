package com.free.knowledge.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * embedding 服务的独立 HTTP 客户端配置。
 * <p>
 * 刻意不使用 {@code @LoadBalanced}：embedding 服务是外部（或内网独立）地址，
 * 不在 Nacos 服务发现里；也不能复用带 LLM 凭据的客户端。
 */
@Configuration
public class EmbeddingConfig {

    @Bean
    public RestTemplate embeddingRestTemplate(KnowledgeProperties properties) {
        KnowledgeProperties.Embedding embedding = properties.getEmbedding();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(millis(embedding.getConnectTimeout(), 2_000));
        factory.setReadTimeout(millis(embedding.getReadTimeout(), 15_000));
        return new RestTemplate(factory);
    }

    private int millis(java.time.Duration value, int fallback) {
        return value == null ? fallback : (int) Math.max(value.toMillis(), 1L);
    }
}
