package com.free.ai.config;

import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * free-ai → free-page 的只读调用配置，仅用于校验生成结果里的资源引用是否存在。
 * <p>
 * 资源核对是增强信息：free-page 不可达时校验降级为 warning（RESOURCE_UNREACHABLE），
 * 不阻塞生成。该 RestTemplate 不带任何 LLM 凭据。
 */
@Configuration
public class ValidationClientConfig {

    @Bean
    @LoadBalanced
    public RestTemplate pageResourceRestTemplate(AiProperties properties) {
        AiProperties.Validation validation = properties.getValidation();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeoutMillis(
                validation == null ? null : validation.getConnectTimeout(), 500));
        factory.setReadTimeout(timeoutMillis(
                validation == null ? null : validation.getReadTimeout(), 2000));
        return new RestTemplate(factory);
    }

    private int timeoutMillis(java.time.Duration value, int fallback) {
        return value == null ? fallback : (int) Math.max(value.toMillis(), 1L);
    }
}
