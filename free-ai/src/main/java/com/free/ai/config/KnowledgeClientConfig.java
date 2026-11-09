package com.free.ai.config;

import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * free-ai → free-knowledge 的只读调用配置。
 * <p>
 * 生成链路不能因为知识域不可用而失败：连接 500ms、读 1500ms，超时后由
 * {@code KnowledgeComponentCatalogProvider} 降级为「不带目录」，并做短负缓存。
 * 该 RestTemplate 不带任何 LLM 凭据。
 */
@Configuration
public class KnowledgeClientConfig {

    @Bean
    @LoadBalanced
    public RestTemplate knowledgeRestTemplate(AiProperties properties) {
        AiProperties.Knowledge knowledge = properties.getKnowledge();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeoutMillis(
                knowledge == null ? null : knowledge.getConnectTimeout(), 500));
        factory.setReadTimeout(timeoutMillis(
                knowledge == null ? null : knowledge.getReadTimeout(), 1500));
        return new RestTemplate(factory);
    }

    /**
     * 内部检索专用：读超时按 {@code ai.knowledge.retrieve-timeout}（默认 2500ms）。
     * <p>
     * 不能和组件目录共用同一个 RestTemplate —— 目录要求快失败（1.5s），检索允许更慢，
     * 共用一个读超时会让其中一侧被迫妥协。
     */
    @Bean
    @LoadBalanced
    public RestTemplate knowledgeRetrieveRestTemplate(AiProperties properties) {
        AiProperties.Knowledge knowledge = properties.getKnowledge();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeoutMillis(
                knowledge == null ? null : knowledge.getConnectTimeout(), 500));
        factory.setReadTimeout(timeoutMillis(
                knowledge == null ? null : knowledge.getRetrieveTimeout(), 2500));
        return new RestTemplate(factory);
    }

    private int timeoutMillis(java.time.Duration value, int fallback) {
        return value == null ? fallback : (int) Math.max(value.toMillis(), 1L);
    }
}
