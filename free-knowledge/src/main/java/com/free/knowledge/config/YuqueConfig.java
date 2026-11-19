package com.free.knowledge.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.time.Duration;

/**
 * 语雀 REST 客户端配置。
 * <p>
 * 与 Confluence 同理：独立 RestTemplate，不参与 Nacos 负载均衡、不复用
 * embedding / Qdrant / LLM 的客户端。明确关闭 3xx 自动跟随——语雀登录态失效时
 * 可能重定向到登录页，跟随会把 Cookie 带到非白名单主机，也会把 HTML 当成 JSON 解析。
 */
@Configuration
public class YuqueConfig {

    @Bean("yuqueRestTemplate")
    public RestTemplate yuqueRestTemplate(KnowledgeProperties properties) {
        KnowledgeProperties.Yuque yuque = properties.getYuque();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String httpMethod)
                    throws IOException {
                super.prepareConnection(connection, httpMethod);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(millis(yuque.getConnectTimeout(), 3_000));
        factory.setReadTimeout(millis(yuque.getReadTimeout(), 20_000));
        return new RestTemplate(factory);
    }

    private int millis(Duration value, int fallback) {
        return value == null ? fallback : (int) Math.max(value.toMillis(), 1L);
    }
}
