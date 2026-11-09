package com.free.knowledge.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.time.Duration;

/**
 * Confluence REST 客户端配置。
 * <p>
 * 独立 RestTemplate：不参与 Nacos 负载均衡、不复用 embedding / Qdrant / LLM 的客户端。
 * 明确关闭 3xx 自动跟随：Confluence 返回重定向时视为失败，避免把请求带到非白名单主机。
 */
@Configuration
public class ConfluenceConfig {

    @Bean("confluenceRestTemplate")
    public RestTemplate confluenceRestTemplate(KnowledgeProperties properties) {
        KnowledgeProperties.Confluence confluence = properties.getConfluence();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String httpMethod)
                    throws IOException {
                super.prepareConnection(connection, httpMethod);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(millis(confluence.getConnectTimeout(), 3_000));
        factory.setReadTimeout(millis(confluence.getReadTimeout(), 15_000));
        return new RestTemplate(factory);
    }

    private int millis(Duration value, int fallback) {
        return value == null ? fallback : (int) Math.max(value.toMillis(), 1L);
    }
}
